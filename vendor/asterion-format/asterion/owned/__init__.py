"""Asterion-owned trainable mechanisms and native production paths.

Importing this package neither initializes a model nor downloads parameters.
Construction, acquisition, inference, and acceptance are separate operations.
"""
from .contracts import Architecture, Budget, NativeContext, NativeHandle, OwnedFault

__all__ = ["Architecture", "Budget", "NativeContext", "NativeHandle", "OwnedFault"]


def create_model(architecture):
    from .networks import create_model as create
    return create(architecture)


def load_bundle(path, expected_digest, grant, *, device="cpu", max_bytes):
    from .bundle import OwnedBundle
    return OwnedBundle.load(path, expected_digest, grant, device=device, max_bytes=max_bytes)
