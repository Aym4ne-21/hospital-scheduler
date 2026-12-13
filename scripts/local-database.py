#!/usr/bin/env python3
"""Start/stop a private, persistent local PostgreSQL instance without changing system databases."""
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys

root=Path(__file__).resolve().parent.parent
home=Path.home()
state=home/'.local/share/hospital-scheduler'
data=state/'postgres'
profiles=home/'.config/hospital-scheduler/databases.properties'
port=os.environ.get('HOSPITAL_LOCAL_PORT','55432')
command=sys.argv[1] if len(sys.argv)>1 else 'start'
pg_candidates=sorted(Path('/usr/lib/postgresql').glob('*/bin'),key=lambda p:int(p.parent.name),reverse=True)
pgbin=pg_candidates[0] if pg_candidates else Path(shutil.which('pg_ctl') or '').parent
if not (pgbin/'pg_ctl').is_file():raise SystemExit('Install the PostgreSQL server tools, or configure your existing local database in the application.')
state.mkdir(parents=True,exist_ok=True)
password_file=state/'password'
if command=='stop':
    subprocess.run([str(pgbin/'pg_ctl'),'-D',str(data),'stop','-m','fast'],check=True)
    raise SystemExit(0)
if command=='status':
    raise SystemExit(subprocess.run([str(pgbin/'pg_ctl'),'-D',str(data),'status']).returncode)
if command!='start':raise SystemExit('Use start, stop or status')
os.umask(0o077)
if not password_file.exists():password_file.write_text(secrets.token_urlsafe(32)+'\n');password_file.chmod(0o600)
password=password_file.read_text().strip()
if not (data/'PG_VERSION').exists():
    subprocess.run([str(pgbin/'initdb'),'-D',str(data),'-U','scheduler','--pwfile='+str(password_file),
                    '--auth-local=scram-sha-256','--auth-host=scram-sha-256'],check=True,stdout=subprocess.DEVNULL)
if subprocess.run([str(pgbin/'pg_ctl'),'-D',str(data),'status'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode:
    subprocess.run([str(pgbin/'pg_ctl'),'-D',str(data),'-l',str(state/'server.log'),'-o',f'-h 127.0.0.1 -p {port} -k {state}','start'],check=True)
env=dict(os.environ,PGHOST='127.0.0.1',PGPORT=port,PGUSER='scheduler',PGPASSWORD=password,PGDATABASE='postgres')
exists=subprocess.check_output(['psql','-X','--no-password','-Atc',"SELECT 1 FROM pg_database WHERE datname='hospital_scheduler'"],env=env,text=True).strip()
if not exists:subprocess.run(['createdb','hospital_scheduler'],env=env,check=True)
env['PGDATABASE']='hospital_scheduler'
subprocess.run(['bash',str(root/'scheduler-persistence/scripts/migrate-database.sh')],env=env,check=True,stdout=subprocess.DEVNULL)
profiles.parent.mkdir(parents=True,exist_ok=True)
# Retain a previously configured remote profile; replace only the managed local profile.
old=profiles.read_text().splitlines() if profiles.exists() else []
retained=[line for line in old if not line.startswith(('local.','active='))]
retained+=['active=LOCAL',f'local.url=jdbc:postgresql://127.0.0.1:{port}/hospital_scheduler','local.user=scheduler','local.password='+password]
profiles.write_text('\n'.join(retained)+'\n');profiles.chmod(0o600)
print('Persistent local PostgreSQL is ready on 127.0.0.1:'+port+'. Private connection profile saved.')
