"""Guard deployment boundaries without AWS credentials or application dependencies."""
import importlib.util
import json
import sys
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]


def load(name):
    spec = importlib.util.spec_from_file_location(name, ROOT / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    with patch.object(sys, "path", [str(ROOT), *sys.path]):
        spec.loader.exec_module(module)
    return module


class EC2ReleaseSafetyTest(unittest.TestCase):
    def test_stale_source_cannot_reuse_or_publish_an_image(self):
        module = load("ec2_release")
        with (
            patch.object(module, "verify_release", create=True, side_effect=RuntimeError("stale main")),
            patch.object(module, "aws", side_effect=AssertionError("Stale source must not reach ECR")),
        ):
            with self.assertRaises(RuntimeError):
                module.resolve_image("be", "a" * 40, build=True)

    def test_stale_source_cannot_send_a_deployment(self):
        module = load("ec2_release")
        with (
            patch.dict("os.environ", {"STAR23_PRODUCTION_READY": "true"}),
            patch.object(module, "verify_release", create=True, side_effect=RuntimeError("stale main")),
            patch.object(module, "aws", side_effect=AssertionError("Stale source must not reach SSM")),
        ):
            with self.assertRaises(RuntimeError):
                module.request_deployment("be", "sha256:" + "b" * 64, check_only=False)

    def test_invalid_image_identifiers_cannot_reach_aws(self):
        self.assertTrue((ROOT / 'ec2_release.py').exists(), 'EC2 deployment client is missing')
        module = load('ec2_release')
        for tag in ['v1;id', '-bad', 'other/repo', '', 'a' * 129]:
            with self.subTest(tag=tag), patch.object(module, 'aws', side_effect=AssertionError('AWS must not be reached')):
                with self.assertRaises(ValueError):
                    module.resolve_image('be', tag, build=False)

    def test_another_aws_account_cannot_reach_ecr_or_ssm(self):
        self.assertTrue((ROOT / 'ec2_release.py').exists(), 'EC2 deployment client is missing')
        module = load('ec2_release')
        calls = []
        def aws(*args, **kwargs):
            calls.append(args)
            if args == ('sts', 'get-caller-identity'):
                return {'Account': '975779326240'}
            self.fail('Wrong account reached a service mutation')
        with patch.object(module, 'aws', side_effect=aws):
            with self.assertRaises(RuntimeError):
                module.resolve_image('be', 'v1.8.1', build=False)
        self.assertEqual(len(calls), 1)

    def test_existing_production_image_is_reused_without_build(self):
        self.assertTrue((ROOT / 'ec2_release.py').exists(), 'EC2 deployment client is missing')
        module = load('ec2_release')
        digest = 'sha256:' + 'b' * 64
        def aws(*args, **kwargs):
            if args == ('sts', 'get-caller-identity'):
                return {'Account': '549303709378'}
            if args[:2] == ('ecr', 'describe-images'):
                return {'imageDetails': [{'imageDigest': digest}]}
            self.fail('Existing image must not be pushed or rebuilt')
        with patch.object(module, 'verify_release'), patch.object(module, 'aws', side_effect=aws), patch.object(module, 'build_image', side_effect=AssertionError('Unexpected build')):
            self.assertEqual(module.resolve_image('be', 'v1.8.1', build=True), digest)

    def test_permission_denial_cannot_trigger_a_build(self):
        module = load('ec2_release')
        def aws(*args, **kwargs):
            if args == ('sts', 'get-caller-identity'):
                return {'Account': '549303709378'}
            raise module.AWSFailure('AccessDeniedException')
        with patch.object(module, 'verify_release'), patch.object(module, 'aws', side_effect=aws), patch.object(module, 'build_image', side_effect=AssertionError('Permission error must not build')):
            with self.assertRaises(RuntimeError):
                module.resolve_image('be', 'v1.8.1', build=True)

    def test_closed_host_gate_cannot_replace_a_container(self):
        module = load('ec2_deploy_host')
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'compose.json'
            path.write_text(json.dumps({'services': {'be': {'image': 'old'}}}))
            with patch.object(module, 'run', return_value=b'{"Account":"549303709378"}'), patch.object(module, 'deploy', side_effect=AssertionError('Host gate must block deploy')):
                with self.assertRaises(RuntimeError):
                    module.execute(path, 'be', 'sha256:' + 'b' * 64, False, Path(directory) / 'not-enabled')
            self.assertEqual(json.loads(path.read_text())['services']['be']['image'], 'old')

    def test_closed_migration_gate_cannot_send_a_deployment(self):
        self.assertTrue((ROOT / 'ec2_release.py').exists(), 'EC2 deployment client is missing')
        module = load('ec2_release')
        with patch.dict('os.environ', {'STAR23_PRODUCTION_READY': 'false'}), patch.object(module, 'aws', side_effect=AssertionError('AWS must not be reached')):
            with self.assertRaises(RuntimeError):
                module.request_deployment('be', 'sha256:' + 'b' * 64, check_only=False)

    def test_failed_health_restores_previous_image_and_preserves_other_service(self):
        self.assertTrue((ROOT / 'ec2_deploy_host.py').exists(), 'EC2 host deployment helper is missing')
        module = load('ec2_deploy_host')
        initial = {'services': {'be': {'image': 'old-be', 'environment': {'PASSWORD': 'literal$$value'}}, 'ai': {'image': 'old-ai'}}}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'compose.json'
            path.write_text(json.dumps(initial))
            events = []
            def command(arguments, **kwargs):
                events.append(arguments)
                return b''
            with patch.object(module, 'run', side_effect=command), patch.object(module, 'wait_healthy', side_effect=RuntimeError('health failed')):
                with self.assertRaises(RuntimeError):
                    module.deploy(path, 'be', 'sha256:' + 'a' * 64)
            self.assertEqual(json.loads(path.read_text()), initial)
            up = [event for event in events if 'up' in event]
            self.assertEqual(len(up), 2, 'Failed service must be restored and started again')
            self.assertTrue(all(event[-1] == 'be' for event in up), 'AI must never restart during a BE release')
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)

    def test_check_only_does_not_start_any_containers(self):
        self.assertTrue((ROOT / 'ec2_deploy_host.py').exists(), 'EC2 host deployment helper is missing')
        module = load('ec2_deploy_host')
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'compose.json'
            path.write_text(json.dumps({'services': {'be': {'image': 'old'}}}))
            with patch.object(module, 'run', return_value=b'{"Account":"549303709378"}'), patch.object(module, 'deploy', side_effect=AssertionError('Must not deploy')):
                result = module.execute(path, 'be', 'sha256:' + 'b' * 64, True, Path(directory) / 'not-enabled')
            self.assertEqual(result['status'], 'verified')
            self.assertEqual(json.loads(path.read_text())['services']['be']['image'], 'old')


if __name__ == '__main__':
    unittest.main()
