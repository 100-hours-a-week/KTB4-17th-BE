Production deploys to account `549303709378`, Seoul, using GitHub OIDC and a component-specific SSM document. No SSH key or AWS access key is stored in Actions.

`STAR23_PRODUCTION_READY` must be `true` and the operator must enable `/opt/star23/migration/production-enabled` on the EC2 host before any deployment. Manual `verify` mode only resolves an existing image and verifies access; it does not build images or start containers. CI-only changes do not trigger production releases.

Existing image tags are reused. A missing image may be built only from a commit or release tag contained in `origin/main`. The application Dockerfile and source remain unchanged. Deployment uses the resolved ECR digest, a shared host lock, existing protected runtime settings, and health checks. AI runs the existing Alembic migration before container replacement. A failed health check restores the previous container configuration; database migrations require separate recovery if they changed the schema.

The host helper is operator-installed and is not replaced by the GitHub role. Changes to `ci/ec2_deploy_host.py` need operator installation and verification. Existing staging/development workflows retain their separate settings.
