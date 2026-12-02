"""Exclusive file locks on macOS, Linux and Windows.

On macOS and Linux a record lock (lockf) is the POSIX lock Java's FileChannel.lock takes, and a plain one
is a flock. Windows has only one kind, the byte-range lock Java takes there too; these lock the first byte,
which overlaps Java's whole-file lock. A Windows lock belongs to its file handle, so a second handle in the
same process conflicts with it, as a flock does.
"""
import sys
import time

if sys.platform == 'win32':
    import msvcrt
else:
    import fcntl


def lock(handle, *, wait=False, record=False):
    """Locks an open file. Without wait, raises BlockingIOError if another holder has it."""
    if sys.platform == 'win32':
        while True:
            handle.seek(0)
            try:
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
                return
            except OSError:
                if not wait:
                    raise BlockingIOError(f'{handle.name} is locked') from None
            time.sleep(0.1)
    (fcntl.lockf if record else fcntl.flock)(handle, fcntl.LOCK_EX | (0 if wait else fcntl.LOCK_NB))


def unlock(handle, *, record=False):
    if sys.platform == 'win32':
        handle.seek(0)
        msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
        return
    (fcntl.lockf if record else fcntl.flock)(handle, fcntl.LOCK_UN)
