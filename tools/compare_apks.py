#!/usr/bin/env python3
"""Whether a signed Kav APK is the same as an unsigned build of it, file by file.

  tools/compare_apks.py <signed APK> <unsigned APK> [--rebuild]

Two files may differ, both because Kav payments travels inside Kav as an APK of its own: assets/kavpay/kavpay.apk, by
its signature alone, and kavpay.json, which holds its SHA-256. With --rebuild the unsigned one is anybody's own build,
which has no key to Kav's server (assets/kav-server-key).
"""
import hashlib
import io
import json
import sys
import zipfile

PAY, PAY_JSON, KEY = 'assets/kavpay/kavpay.apk', 'assets/kavpay/kavpay.json', 'assets/kav-server-key'


def read(apk):
    """Each file's contents: read, never taken from the CRC the zip claims."""
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        if len(names) != len(set(names)):
            sys.exit('  FAIL  a file is in the APK twice')
        return {n: z.read(n) for n in names}


def differences(a, b):
    return sorted(n for n in a.keys() | b.keys() if a.get(n) != b.get(n))


def main():
    signed, unsigned = read(sys.argv[1]), read(sys.argv[2])
    total, differ = len(signed), differences(signed, unsigned)
    print(f'  {total - len([n for n in differ if n in signed])} of {total} files are the same')
    if PAY in differ and PAY in signed and PAY in unsigned:
        pin = json.loads(unsigned[PAY_JSON])
        pin['sha256'] = hashlib.sha256(signed[PAY]).hexdigest()
        if json.loads(signed[PAY_JSON]) == pin and not differences(*(read(io.BytesIO(x[PAY])) for x in (signed, unsigned))):
            differ = [n for n in differ if n not in (PAY, PAY_JSON)]
            print('  Kav payments, the APK inside, is the same apart from its signature')
    if '--rebuild' in sys.argv and KEY in differ and KEY not in unsigned:
        differ.remove(KEY)
        print(f"  only the published APK has {KEY}, the key to Kav's server, which isn't in the code")
    for n in differ[:20]:
        print(f'  FAIL  {n}: ' + ('differs' if n in signed and n in unsigned else 'only in one of them'))
    if differ:
        sys.exit(f'  FAIL  {len(differ)} files are not the same')


main()
