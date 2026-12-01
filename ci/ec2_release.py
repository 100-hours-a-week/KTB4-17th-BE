#!/usr/bin/env python3
"""Publish a trusted main revision and deploy its immutable digest using OIDC/SSM."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time

from release_guard import verify_release

ACCOUNT = '549303709378'
REGION = 'ap-northeast-2'
REGISTRY = ACCOUNT + '.dkr.ecr.' + REGION + '.amazonaws.com'
INSTANCE = 'i-0dc196ed9cd369899'


def run(arguments, **kwargs):
    result = subprocess.run(arguments, capture_output=True, **kwargs)
    if result.returncode:
        # Do not echo tool output: docker/SSM may contain application settings.
        raise RuntimeError('Command failed: ' + arguments[0])
    return result.stdout


class AWSFailure(RuntimeError):
    def __init__(self, code):
        self.code = code
        super().__init__('AWS request failed: ' + code)


def aws(*arguments, **kwargs):
    result = subprocess.run(['aws', '--region', REGION, *arguments, '--output', 'json'], capture_output=True, **kwargs)
    if result.returncode:
        match = re.search(rb'\(([A-Za-z0-9]+)\)', result.stderr)
        raise AWSFailure(match.group(1).decode() if match else 'UnknownError')
    return json.loads(result.stdout)


def validate(component, tag):
    if component not in ('be', 'ai') or not re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}', tag):
        raise ValueError('Invalid component or image tag')


def build_image(component, tag):
    # Only a commit or semantic-release tag already contained in main can be built.
    if not re.fullmatch(r'(?:[0-9a-f]{40}|v[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?)', tag):
        raise ValueError('Build requires a main commit or version tag')
    revision = run(['git', 'rev-parse', '--verify', tag + '^{commit}']).decode().strip()
    if not re.fullmatch(r'[0-9a-f]{40}', revision):
        raise ValueError('Invalid source revision')
    run(['git', 'merge-base', '--is-ancestor', revision, 'origin/main'])
    image = REGISTRY + '/star23/' + component + ':' + tag
    with tempfile.TemporaryDirectory(prefix='star23-build-') as directory:
        context = Path(directory) / 'source'
        context.mkdir()
        archive = Path(directory) / 'source.tar'
        archive.write_bytes(run(['git', 'archive', '--format=tar', revision]))
        run(['tar', '-xf', str(archive), '-C', str(context)])
        environment = dict(os.environ, DOCKER_CONFIG=directory)
        token = run(['aws', '--region', REGION, 'ecr', 'get-login-password'])
        run(['docker', 'login', '--username', 'AWS', '--password-stdin', REGISTRY], input=token, env=environment)
        run(['docker', 'build', '--platform', 'linux/amd64', '--tag', image, str(context)], env=environment)
        verify_release(component, image_tag=tag)
        run(['docker', 'push', image], env=environment)


def resolve_image(component, tag, build=False):
    validate(component, tag)
    if build:
        verify_release(component, image_tag=tag)
    if aws('sts', 'get-caller-identity')['Account'] != ACCOUNT:
        raise RuntimeError('Refusing another AWS account')
    arguments = ('ecr', 'describe-images', '--repository-name', 'star23/' + component, '--image-ids', 'imageTag=' + tag)
    # Inspect AWS error code rather than treating permission/network errors as a missing image.
    try:
        response = aws(*arguments)
    except AWSFailure as error:
        if not build or error.code != 'ImageNotFoundException':
            raise RuntimeError('ECR image lookup failed; no image was published')
        build_image(component, tag)
        response = aws(*arguments)
    images = response.get('imageDetails', [])
    if len(images) != 1 or not re.fullmatch(r'sha256:[0-9a-f]{64}', images[0].get('imageDigest', '')):
        raise RuntimeError('ECR returned an invalid digest')
    return images[0]['imageDigest']


def request_deployment(component, digest, check_only=True):
    if not check_only and os.environ.get('STAR23_PRODUCTION_READY') != 'true':
        raise RuntimeError('Production migration gate is closed')
    if component not in ('be', 'ai') or not re.fullmatch(r'sha256:[0-9a-f]{64}', digest):
        raise ValueError('Invalid deployment identifier')
    if not check_only:
        verify_release(component)
    if aws('sts', 'get-caller-identity')['Account'] != ACCOUNT:
        raise RuntimeError('Refusing another AWS account')
    command = aws('ssm', 'send-command', '--document-name', 'star23-prod-deploy-' + component,
                  '--instance-ids', INSTANCE, '--parameters', json.dumps({'ImageDigest': [digest], 'CheckOnly': [str(check_only).lower()]}),
                  '--comment', 'Star23 ' + component + (' access verification' if check_only else ' immutable release'))['Command']['CommandId']
    deadline = time.monotonic() + 1200
    while time.monotonic() < deadline:
        try:
            result = aws('ssm', 'get-command-invocation', '--command-id', command, '--instance-id', INSTANCE)
        except RuntimeError:
            time.sleep(5)
            continue
        status = result['Status']
        if status == 'Success':
            return {'status': 'verified' if check_only else 'deployed', 'command_id': command, 'digest': digest}
        if status not in ('Pending', 'InProgress', 'Delayed'):
            raise RuntimeError('EC2 deployment did not succeed: ' + status + ' (SSM ' + command + ')')
        time.sleep(5)
    raise RuntimeError('SSM deployment timed out; inspect command ' + command)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--component', choices=['be', 'ai'], required=True)
    parser.add_argument('--image-tag', required=True)
    parser.add_argument('--mode', choices=['verify', 'deploy'], default='verify')
    arguments = parser.parse_args()
    if arguments.mode == 'deploy' and os.environ.get('STAR23_PRODUCTION_READY') != 'true':
        raise RuntimeError('Production migration gate is closed')
    digest = resolve_image(arguments.component, arguments.image_tag, build=arguments.mode == 'deploy')
    print(json.dumps(request_deployment(arguments.component, digest, check_only=arguments.mode == 'verify')))


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, ValueError) as error:
        raise SystemExit(str(error))
