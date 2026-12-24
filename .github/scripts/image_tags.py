"""Yayınlanan imajların etiketlerini satır satır yazar (SPEC 22.3.2, AC-97).

Kullanım: git ls-remote --refs origin 'refs/tags/v*' | python3 image_tags.py <etiket> <commit>
"""

import re
import sys


def stable(tag):
    """Kararlı sürümün sayıları; sürüm adayında ve başka etiketlerde None."""
    match = re.fullmatch(r"v(\d+)\.(\d+)\.(\d+)", tag)
    return match and tuple(map(int, match.groups()))


def image_tags(tag, commit, released):
    """latest yalnızca en büyük kararlı sürümdedir; eskisini yeniden çalıştırmak onu geri almaz."""
    versions = [version for version in map(stable, released) if version]
    newest = stable(tag) and stable(tag) >= max(versions, default=(0,))
    return [commit, tag] + (["latest"] if newest else [])


if __name__ == "__main__":
    released = [line.split("refs/tags/")[1].strip() for line in sys.stdin if "refs/tags/" in line]
    print("\n".join(image_tags(*sys.argv[1:], released)))
