"""Portable private files, atomic publication, and nonblocking exclusive locks.

POSIX keeps its owner/mode and fsync guarantees. Windows checks native owner
and DACL, disallows reparse/hard links, uses CRT byte locks and MoveFileExW
WRITE_THROUGH on the same volume. No security decisions depend on chmod on
Windows. No network, external programs or credential inspection.
"""
import errno
import os
import secrets
import stat
from pathlib import Path

WINDOWS=os.name=="nt"
if WINDOWS:
    from . import _win_private as native
    InsecureFile=native.InsecureFile
    import msvcrt
else:
    import fcntl
    class InsecureFile(OSError):
        pass

def private_directory(path):
    path=Path(path).absolute()
    if WINDOWS:
        return native.private_directory(path)
    info=path.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid!=os.getuid() or info.st_mode&0o077:
        raise InsecureFile("private directory required")
    return path

def create_private_directory(path):
    path=Path(path).absolute()
    if WINDOWS:
        return native.create_private_directory(path)
    path.mkdir(mode=0o700)
    return private_directory(path)

def safe_fd(path,flags):
    if WINDOWS:
        return native.open_private(path,flags)
    fd=os.open(path,flags|getattr(os,"O_NOFOLLOW",0)|getattr(os,"O_NONBLOCK",0),0o600)
    info=os.fstat(fd)
    if (not stat.S_ISREG(info.st_mode) or info.st_uid!=os.getuid() or
            info.st_mode&0o077 or info.st_nlink!=1):
        os.close(fd)
        raise InsecureFile("private regular owner-only file required")
    return fd

def check_file(path):
    fd=safe_fd(path,os.O_RDONLY)
    try:
        return os.fstat(fd)
    finally:
        os.close(fd)

def temp_file(directory,prefix):
    parent=private_directory(directory)
    for _ in range(128):
        target=parent/(prefix+secrets.token_hex(16))
        try:
            return safe_fd(target,os.O_RDWR|os.O_CREAT|os.O_EXCL),target
        except FileExistsError:
            continue
    raise FileExistsError("private temp filename collision")

def temp_directory(directory,prefix):
    parent=private_directory(directory)
    for _ in range(128):
        target=parent/(prefix+secrets.token_hex(16))
        try:
            return create_private_directory(target)
        except FileExistsError:
            continue
    raise FileExistsError("private temp directory collision")

def lock_fd(fd):
    if not WINDOWS:
        fcntl.flock(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)
        return
    position=os.lseek(fd,0,os.SEEK_CUR)
    try:
        os.lseek(fd,0,os.SEEK_SET)
        try:
            msvcrt.locking(fd,msvcrt.LK_NBLCK,1)
        except OSError as error:
            if error.errno in (errno.EACCES,errno.EAGAIN,errno.EDEADLK) or getattr(error,"winerror",None) in (33,36):
                raise BlockingIOError(errno.EAGAIN,"private file lock busy") from None
            raise
    finally:
        os.lseek(fd,position,os.SEEK_SET)

def sync_directory(path):
    if WINDOWS:
        # Windows does not provide portable directory fsync. Every commit
        # rename below uses WRITE_THROUGH; validate the directory here.
        private_directory(path)
        return
    fd=os.open(path,os.O_RDONLY|getattr(os,"O_DIRECTORY",0))
    try:
        os.fsync(fd)
    finally:
        os.close(fd)

def replace_file(source,target):
    source,target=Path(source),Path(target)
    if WINDOWS:
        native.move(source,target,replace=True)
    else:
        os.replace(source,target)
    sync_directory(target.parent)

def publish_new_file(source,target):
    """Atomic no-overwrite publication; the source is removed on success."""
    source,target=Path(source),Path(target)
    if WINDOWS:
        native.move(source,target)
    else:
        os.link(source,target,follow_symlinks=False)
        sync_directory(target.parent)
        source.unlink()
    sync_directory(target.parent)

def publish_directory(source,target):
    source,target=Path(source),Path(target)
    if WINDOWS:
        native.move(source,target)
    else:
        os.rename(source,target)
    sync_directory(target.parent)
