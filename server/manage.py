"""Operator-only maintenance. Run with the same CALLSYNC_DB as the server.
Back up the database before deleting records. Backups have their own retention lifecycle.
"""
import argparse
import getpass
from datetime import datetime, timezone
from .analytics import iso, now
from .db import connect, init_db
from .app import password_hash


def main():
    parser=argparse.ArgumentParser(description='CallSync operator maintenance')
    sub=parser.add_subparsers(dest='command',required=True)
    reset=sub.add_parser('reset-admin-password')
    reset.add_argument('--email',required=True)
    purge=sub.add_parser('purge-calls',help='Dry run by default; requires --execute to delete')
    purge.add_argument('--before',required=True,help='Exclusive UTC date boundary, YYYY-MM-DD')
    purge.add_argument('--employee-id',type=int)
    purge.add_argument('--execute',action='store_true')
    backup=sub.add_parser('backup')
    backup.add_argument('--output',required=True,help='New path for a consistent SQLite backup')
    args=parser.parse_args();init_db()
    with connect() as db:
        if args.command=='reset-admin-password':
            password=getpass.getpass('New admin password (12+ characters): ')
            if len(password)<12 or password!=getpass.getpass('Confirm password: '): parser.error('Passwords must match and be at least 12 characters')
            row=db.execute('SELECT id FROM admins WHERE email=?',(args.email.lower(),)).fetchone()
            if not row: parser.error('Administrator not found')
            db.execute('UPDATE admins SET password_hash=? WHERE id=?',(password_hash(password),row['id']))
            db.execute('DELETE FROM sessions WHERE admin_id=?',(row['id'],))
            print('Password reset; all existing admin sessions revoked.')
        elif args.command=='purge-calls':
            try: before=iso(datetime.strptime(args.before,'%Y-%m-%d').replace(tzinfo=timezone.utc))
            except ValueError: parser.error('Use YYYY-MM-DD')
            where='started_at<?';params=[before]
            if args.employee_id: where+=' AND employee_id=?';params.append(args.employee_id)
            count=db.execute('SELECT COUNT(*) FROM calls WHERE '+where,params).fetchone()[0]
            print(f'{count} call records match the UTC boundary.')
            if args.execute:
                db.execute('DELETE FROM calls WHERE '+where,params)
                db.execute('INSERT INTO audit(at,action,detail) VALUES(?,?,?)',(now(),'calls.purged',f'{count} before {before}; employee={args.employee_id}'))
                print('Deleted. Manage old backups and encrypted disk lifecycle separately; SQL deletion is not secure disk erasure.')
            else: print('Dry run only. Add --execute after verifying your retention policy and backup.')
        else:
            import sqlite3
            from pathlib import Path
            if Path(args.output).exists(): parser.error('Backup output already exists; choose a new file')
            target=sqlite3.connect(args.output)
            try: db.backup(target)
            finally: target.close()
            print('Consistent backup created. Encrypt and restrict access to this file.')

if __name__=='__main__': main()
