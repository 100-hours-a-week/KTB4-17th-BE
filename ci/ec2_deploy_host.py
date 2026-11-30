#!/usr/bin/env python3
"""Operator-installed deployment helper. Runtime configuration never leaves EC2."""
import argparse
import copy
import fcntl
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import urllib.request

ACCOUNT = '549303709378'
REGION = 'ap-northeast-2'
REGISTRY = ACCOUNT + '.dkr.ecr.' + REGION + '.amazonaws.com'


def run(arguments, **kwargs):
    result = subprocess.run(arguments, capture_output=True, **kwargs)
    if result.returncode:
        raise RuntimeError('Deployment command failed: ' + arguments[0])
    return result.stdout


def write_compose(path, contents):
    descriptor, filename = tempfile.mkstemp(prefix='.compose-', dir=str(path.parent))
    try:
        os.fchmod(descriptor, 0o600)
        with os.fdopen(descriptor, 'w') as output:
            json.dump(contents, output)
        os.replace(filename, path)
    finally:
        if os.path.exists(filename):
            os.unlink(filename)


def wait_healthy(path, component):
    compose = ['docker', 'compose', '-f', str(path)]
    deadline = time.monotonic() + 240
    while time.monotonic() < deadline:
        container = run(compose + ['ps', '--quiet', component]).decode().strip()
        if container:
            item = json.loads(run(['docker', 'inspect', container]))[0]
            state = item['State']
            health = state.get('Health', {}).get('Status')
            if not state.get('Running') or health == 'unhealthy':
                raise RuntimeError(component + ' stopped or became unhealthy')
            if health == 'healthy':
                return
            if component == 'be' and health is None:
                # BE image has no Docker healthcheck; probe its bridge address directly.
                for network in item['NetworkSettings']['Networks'].values():
                    address = network.get('IPAddress')
                    if address:
                        try:
                            with urllib.request.urlopen('http://' + address + ':8080/actuator/health', timeout=4) as response:
                                if response.status == 200 and json.load(response).get('status') == 'UP':
                                    return
                        except (OSError, ValueError):
                            pass
        time.sleep(5)
    raise RuntimeError(component + ' health check timed out')


def deploy(path, component, digest):
    before = json.loads(path.read_text())
    after = copy.deepcopy(before)
    after['services'][component]['image'] = REGISTRY + '/star23/' + component + '@' + digest
    compose = ['docker', 'compose', '-f', str(path)]
    try:
        write_compose(path, after)
        run(compose + ['config', '--quiet'])
        run(compose + ['pull', '--quiet', component])
        if component == 'ai':
            run(compose + ['run', '--rm', '--no-deps', '--entrypoint', '/code/.venv/bin/alembic', 'ai', 'upgrade', 'head'])
        run(compose + ['up', '--detach', '--no-deps', component])
        wait_healthy(path, component)
        run(compose + ['exec', '--no-TTY', 'nginx', 'nginx', '-s', 'reload'])
    except Exception:
        write_compose(path, before)
        run(compose + ['up', '--detach', '--no-deps', component])
        run(compose + ['exec', '--no-TTY', 'nginx', 'nginx', '-s', 'reload'])
        # Database schema changes are not rolled back automatically.
        raise RuntimeError('Release failed; previous container configuration restored. Inspect database migration separately.') from None


def execute(path, component, digest, check_only, marker):
    if component not in ('be', 'ai') or not re.fullmatch(r'sha256:[a-f0-9]{64}', digest):
        raise ValueError('Invalid deployment identifier')
    identity = json.loads(run(['aws', '--region', REGION, 'sts', 'get-caller-identity', '--output', 'json']))
    if identity['Account'] != ACCOUNT:
        raise RuntimeError('Wrong host account')
    config = json.loads(path.read_text())
    if component not in config['services']:
        raise RuntimeError('Missing runtime service')
    run(['aws', '--region', REGION, 'ecr', 'describe-images', '--repository-name', 'star23/' + component, '--image-ids', 'imageDigest=' + digest, '--output', 'json'])
    if check_only:
        return {'status': 'verified', 'component': component, 'digest': digest}
    if not marker.is_file():
        raise RuntimeError('Production migration gate is closed on host')
    with tempfile.TemporaryDirectory(prefix='registry-', dir=str(path.parent)) as directory:
        # The shared host lock covers both repositories; registry credentials are ephemeral.
        os.environ['DOCKER_CONFIG'] = directory
        token = run(['aws', '--region', REGION, 'ecr', 'get-login-password'])
        run(['docker', 'login', '--username', 'AWS', '--password-stdin', REGISTRY], input=token)
        deploy(path, component, digest)
    return {'status': 'deployed', 'component': component, 'digest': digest}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--component', choices=['be', 'ai'], required=True)
    parser.add_argument('--digest', required=True)
    parser.add_argument('--check-only', choices=['true', 'false'], default='true')
    args = parser.parse_args()
    os.umask(0o077)
    with open('/opt/star23/migration/deployment.lock', 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        result = execute(Path('/opt/star23/compose.production.json'), args.component, args.digest,
                         args.check_only == 'true', Path('/opt/star23/migration/production-enabled'))
    print(json.dumps(result))


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, ValueError) as error:
        raise SystemExit(str(error))
