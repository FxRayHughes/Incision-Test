"""Run isolated Paper nodes sequentially. Every node keeps its own log and artifact hashes."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile

repo = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument('suite', choices=['mixed', 'player', 'jmh'])
parser.add_argument('out', type=Path)
parser.add_argument('--server', type=Path, default=repo.parent / 'test-service/incision-1.21.11')
parser.add_argument('--fixtures', type=Path, required=True)
parser.add_argument('--adyeshach', type=Path)
parser.add_argument('--peer', type=Path)
parser.add_argument('--backend', choices=['both', 'jvmti', 'instrumentation'], default='both')
parser.add_argument('--port', type=int, default=25660)
args = parser.parse_args()
versions = {'before': '6.5.0-960ed04-local-dev', 'after': '6.5.2-ec44534-local-dev'}
server = args.server.resolve(strict=True)
out = args.out.resolve()
out.mkdir(exist_ok=False)
fixtures = args.fixtures.resolve(strict=True)
history = args.peer or server / 'plugins/Incision-Bridge-Peer-1.0.0.jar'
ady = args.adyeshach or fixtures / 'ady-i4/plugins/Adyeshach.jar'
checks = {}


def verify(jar, stage):
    with zipfile.ZipFile(jar) as archive:
        data = archive.read('META-INF/taboolib/manifest.properties').decode().splitlines()
    version = next(line.split('=', 1)[1] for line in data if line.startswith('version='))
    if version != versions[stage]:
        raise ValueError(f'{jar}: {version} != {versions[stage]}')
    checks[str(jar)] = {'declared': version, 'sha256': hashlib.sha256(jar.read_bytes()).hexdigest()}


def verify_pair(root, stage):
    verify(root / 'build/libs/Incision-Test-1.0.0.jar', stage)
    verify(root / 'bridge-peer/build/libs/bridge-peer-1.0.0.jar', stage)


if args.suite == 'jmh':
    for label in versions:
        verify_pair(fixtures / 'jmh-pair' / label, label)
else:
    verify_pair(repo, 'after')
    ady = ady.resolve(strict=True)
    if args.suite == 'mixed':
        history = history.resolve(strict=True)
        verify(history, 'before')
        if not args.peer and checks[str(history)]['sha256'] != '0f1e1e9139769ce715cd75b402462af4b5255cf79edabc9ddb76e4814191f336':
            raise ValueError('模板里的历史 peer 已变化；请核对来源并用 --peer 显式指定')
        for variant in ['third-first.jar', 'third-last.jar']:
            verify(fixtures / variant, 'after')
(out / 'inputs.json').write_text(json.dumps(checks, indent=2))

statuses = {}


def run(label, backend, stage, *extra):
    node = f'{label}-{backend}'
    command = ['node', repo / 'scripts/run-live.mjs', '--server', server, '--isolate', out / node,
               '--backend', backend, '--runtime', versions[stage], '--port', str(args.port + len(statuses)), *extra]
    print('Running', node, flush=True)
    statuses[node] = subprocess.run(command).returncode
    (out / 'status.json').write_text(json.dumps(statuses, indent=2))


backends = ['jvmti', 'instrumentation'] if args.backend == 'both' else [args.backend]
for backend in backends:
    if args.suite == 'jmh':
        for stage in versions:
            run(stage, backend, stage, '--jmh', 'only', '--project', fixtures / 'jmh-pair' / stage)
    elif args.suite == 'player':
        run('player', backend, 'after', '--adyeshach', ady, '--player-cases', 'all')
    else:
        for order, filename in [('peer-first', 'third-last.jar'), ('third-first', 'third-first.jar')]:
            run(order, backend, 'after', '--adyeshach', ady, '--peer', history,
                '--third', fixtures / filename, '--order', order)

if any(statuses.values()):
    raise SystemExit(f'失败节点：{statuses}')
if args.suite == 'jmh':
    subprocess.run(['node', repo / 'scripts/compare-jmh.mjs', out, *backends], check=True)
