"""Native Windows private storage primitives, using only the Python stdlib.

Require an owner-only directory and a non-null DACL with no allow ACE for
any principal other than the actual current user or LocalSystem. Do not use
POSIX chmod as Windows authorization evidence. Open reparse points themselves,
inspect the same handle used for data access, and reject hard-linked files.
"""
import ctypes as C
from ctypes import wintypes as W
from functools import lru_cache
import msvcrt
import os
from pathlib import Path

class InsecureFile(OSError):
    pass

K=C.WinDLL("kernel32",use_last_error=True)
A=C.WinDLL("advapi32",use_last_error=True)
P=C.c_void_p
D=W.DWORD
B=W.BOOL
H=W.HANDLE
LPD=C.POINTER(D)
LPP=C.POINTER(P)
INVALID=C.c_void_p(-1).value
SYSTEM_SID="S-1-5-18"
READ_CONTROL=0x00020000
READ_ATTRIBUTES=0x80
GENERIC_READ=0x80000000
GENERIC_WRITE=0x40000000
OPEN_EXISTING=3
OPEN_ALWAYS=4
CREATE_NEW=1
SHARE=1|2|4
REPARSE=0x400
DIRECTORY=0x10
FILE_FLAG_OPEN_REPARSE_POINT=0x00200000
FILE_FLAG_BACKUP_SEMANTICS=0x02000000

class FILE_INFO(C.Structure):
    _fields_=[("attributes",D),("created",W.FILETIME),("accessed",W.FILETIME),
              ("written",W.FILETIME),("volume",D),("size_high",D),("size_low",D),
              ("links",D),("index_high",D),("index_low",D)]

class ACL_INFO(C.Structure):
    _fields_=[("count",D),("used",D),("free",D)]

class ACE_HEADER(C.Structure):
    _fields_=[("type",C.c_ubyte),("flags",C.c_ubyte),("size",W.WORD)]

class SECURITY_ATTRIBUTES(C.Structure):
    _fields_=[("length",D),("descriptor",P),("inherit",B)]

def bind(lib,name,result,args):
    fn=getattr(lib,name)
    fn.restype=result
    fn.argtypes=args
    return fn

CreateFile=bind(K,"CreateFileW",H,[W.LPCWSTR,D,D,P,D,D,H])
CloseHandle=bind(K,"CloseHandle",B,[H])
GetFileInformation=bind(K,"GetFileInformationByHandle",B,[H,C.POINTER(FILE_INFO)])
GetFileType=bind(K,"GetFileType",D,[H])
GetCurrentProcess=bind(K,"GetCurrentProcess",H,[])
LocalFree=bind(K,"LocalFree",P,[P])
OpenProcessToken=bind(A,"OpenProcessToken",B,[H,D,C.POINTER(H)])
GetTokenInformation=bind(A,"GetTokenInformation",B,[H,D,P,D,LPD])
IsValidSid=bind(A,"IsValidSid",B,[P])
GetLengthSid=bind(A,"GetLengthSid",D,[P])
ConvertSid=bind(A,"ConvertSidToStringSidW",B,[P,LPP])
GetSecurityInfo=bind(A,"GetSecurityInfo",D,[H,D,D,LPP,LPP,LPP,LPP,LPP])
GetAclInformation=bind(A,"GetAclInformation",B,[P,P,D,D])
GetAce=bind(A,"GetAce",B,[P,D,LPP])
ConvertSD=bind(A,"ConvertStringSecurityDescriptorToSecurityDescriptorW",B,[W.LPCWSTR,D,LPP,LPD])
CreateDirectory=bind(K,"CreateDirectoryW",B,[W.LPCWSTR,C.POINTER(SECURITY_ATTRIBUTES)])
MoveFile=bind(K,"MoveFileExW",B,[W.LPCWSTR,W.LPCWSTR,D])

def error():
    return C.WinError(C.get_last_error())

def sid_string(sid):
    if not sid or not IsValidSid(sid):
        raise InsecureFile("invalid Windows security principal")
    value=P()
    if not ConvertSid(sid,C.byref(value)):
        raise error()
    try:
        return C.wstring_at(value)
    finally:
        LocalFree(value)

@lru_cache(maxsize=1)
def current_sid():
    token=H()
    if not OpenProcessToken(GetCurrentProcess(),8,C.byref(token)):
        raise error()
    try:
        length=D()
        GetTokenInformation(token,1,None,0,C.byref(length))
        if length.value<=0 or length.value>65536:
            raise InsecureFile("Windows process identity unavailable")
        buf=C.create_string_buffer(length.value)
        if not GetTokenInformation(token,1,buf,length,C.byref(length)):
            raise error()
        sid=C.cast(buf,C.POINTER(P))[0]
        return sid_string(sid)
    finally:
        CloseHandle(token)

def _handle(path,access,creation=OPEN_EXISTING,directory=False,attrs=None):
    flags=FILE_FLAG_OPEN_REPARSE_POINT
    if directory:
        flags|=FILE_FLAG_BACKUP_SEMANTICS
    else:
        flags|=0x80  # FILE_ATTRIBUTE_NORMAL
    value=CreateFile(str(Path(path).absolute()),access|READ_CONTROL|READ_ATTRIBUTES,
                     SHARE,C.byref(attrs) if attrs is not None else None,creation,flags,None)
    if value==INVALID or value is None:
        raise error()
    return value

def validate_handle(handle,directory=False):
    info=FILE_INFO()
    if not GetFileInformation(handle,C.byref(info)):
        raise error()
    if (GetFileType(handle)!=1 or info.attributes&REPARSE or
            bool(info.attributes&DIRECTORY)!=directory or
            (not directory and info.links!=1)):
        raise InsecureFile("reparse point, special file, or hard link rejected")
    owner=P();dacl=P();descriptor=P()
    code=GetSecurityInfo(handle,1,1|4,C.byref(owner),None,C.byref(dacl),None,C.byref(descriptor))
    if code:
        raise C.WinError(code)
    try:
        user=current_sid()
        if not owner.value or sid_string(owner)!=user or not dacl.value:
            raise InsecureFile("Windows private storage owner or ACL invalid")
        info=ACL_INFO()
        if not GetAclInformation(dacl,C.byref(info),C.sizeof(info),2) or info.count>4096:
            raise InsecureFile("Windows ACL unavailable")
        owner_allow=False
        for index in range(info.count):
            ace=P()
            if not GetAce(dacl,index,C.byref(ace)):
                raise error()
            header=C.cast(ace,C.POINTER(ACE_HEADER)).contents
            # Simple allow/deny ACEs have SID at offset 8. Unknown object,
            # conditional or callback ACEs are not interpreted permissively.
            if header.type not in (0,1) or header.size<16:
                raise InsecureFile("unsupported Windows ACL entry")
            sid=P(ace.value+8)
            if not IsValidSid(sid) or GetLengthSid(sid)>header.size-8:
                raise InsecureFile("invalid Windows ACL SID")
            principal=sid_string(sid)
            if header.type==0:
                if principal not in (user,SYSTEM_SID):
                    raise InsecureFile("Windows ACL grants another principal")
                if principal==user and not header.flags&0x08: # INHERIT_ONLY_ACE
                    owner_allow=True
        if not owner_allow:
            raise InsecureFile("Windows owner access not established")
    finally:
        if descriptor.value:
            LocalFree(descriptor)

def private_directory(path):
    handle=_handle(path,0,directory=True)
    try:
        validate_handle(handle,True)
    finally:
        CloseHandle(handle)
    return Path(path).absolute()

def create_private_directory(path):
    path=Path(path).absolute()
    sid=current_sid()
    descriptor=P()
    # Protected, explicit DACL, inherited by all new files/subdirectories.
    sddl="O:"+sid+"D:P(A;OICI;FA;;;"+sid+")(A;OICI;FA;;;SY)"
    if not ConvertSD(sddl,1,C.byref(descriptor),None):
        raise error()
    try:
        attrs=SECURITY_ATTRIBUTES(C.sizeof(SECURITY_ATTRIBUTES),descriptor,False)
        if not CreateDirectory(str(path),C.byref(attrs)):
            raise error()
    finally:
        LocalFree(descriptor)
    return private_directory(path)

def open_private(path,flags):
    path=Path(path).absolute()
    private_directory(path.parent)
    if flags&os.O_TRUNC:
        raise InsecureFile("truncate before ACL verification rejected")
    access=flags&(os.O_WRONLY|os.O_RDWR)
    desired=(GENERIC_READ|GENERIC_WRITE if access==os.O_RDWR else
             GENERIC_WRITE if access==os.O_WRONLY else GENERIC_READ)
    create=(CREATE_NEW if flags&os.O_CREAT and flags&os.O_EXCL else
            OPEN_ALWAYS if flags&os.O_CREAT else OPEN_EXISTING)
    # An elevated token can have BUILTIN\\Administrators as its default
    # owner even in an owner-only parent. Give every newly created file an
    # explicit user owner and protected DACL at creation, not after writing.
    descriptor=P()
    attrs=None
    if flags&os.O_CREAT:
        sid=current_sid()
        sddl="O:"+sid+"D:P(A;;FA;;;"+sid+")(A;;FA;;;SY)"
        if not ConvertSD(sddl,1,C.byref(descriptor),None):
            raise error()
        attrs=SECURITY_ATTRIBUTES(C.sizeof(SECURITY_ATTRIBUTES),descriptor,False)
    try:
        handle=_handle(path,desired,creation=create,attrs=attrs)
    finally:
        if descriptor.value:
            LocalFree(descriptor)
    try:
        validate_handle(handle)
        fd=msvcrt.open_osfhandle(handle,access|os.O_BINARY|(flags&os.O_APPEND))
        handle=None  # fd now owns the Win32 handle
        return fd
    finally:
        if handle is not None:
            CloseHandle(handle)

def move(source,target,replace=False):
    source,target=Path(source).absolute(),Path(target).absolute()
    if source.parent!=target.parent:
        raise InsecureFile("cross-directory private publication rejected")
    private_directory(source.parent)
    flags=0x8|(0x1 if replace else 0)  # WRITE_THROUGH | REPLACE_EXISTING
    if not MoveFile(str(source),str(target),flags):
        raise error()
