"""Validation for the public-only Tink HPKE key format used by chat protocol v1."""

import base64
import json

from cryptography.hazmat.primitives.asymmetric import x25519


def _unique_object(pairs):
    result = {}
    for name, value in pairs:
        if name in result:
            raise ValueError("Duplicate key field")
        result[name] = value
    return result


def validate_encryption_public_key(value: str) -> None:
    """Accepts one enabled public X25519/HKDF-SHA256/AES256-GCM Tink key.

    The binary value is the canonical HpkePublicKey protobuf emitted by Android
    Tink: version 0 (omitted), params {kem:1, kdf:1, aead:2}, public_key:32 bytes.
    Restricting this v1 wire format also rejects private keysets and extra fields.
    See https://github.com/tink-crypto/tink/blob/master/proto/hpke.proto.
    """
    bundle = json.loads(value, object_pairs_hook=_unique_object)
    if not isinstance(bundle, dict) or set(bundle) != {"primaryKeyId", "key"}:
        raise ValueError("Expected a public keyset")
    primary = bundle["primaryKeyId"]
    if type(primary) is not int or not 0 < primary <= 0xFFFFFFFF:
        raise ValueError("Invalid primary key ID")
    if not isinstance(bundle["key"], list) or len(bundle["key"]) != 1:
        raise ValueError("Expected one public key")
    key = bundle["key"][0]
    if not isinstance(key, dict) or set(key) != {"keyData", "status", "keyId", "outputPrefixType"}:
        raise ValueError("Invalid key fields")
    if key["status"] != "ENABLED" or key["outputPrefixType"] != "TINK" or type(key["keyId"]) is not int or key["keyId"] != primary:
        raise ValueError("Invalid primary key")
    data = key["keyData"]
    if not isinstance(data, dict) or set(data) != {"typeUrl", "value", "keyMaterialType"}:
        raise ValueError("Invalid key data")
    if data["typeUrl"] != "type.googleapis.com/google.crypto.tink.HpkePublicKey" or data["keyMaterialType"] != "ASYMMETRIC_PUBLIC":
        raise ValueError("Only public HPKE keys are accepted")
    encoded = data["value"]
    if not isinstance(encoded, str):
        raise ValueError("Invalid public key encoding")
    raw = base64.b64decode(encoded, validate=True)
    if base64.b64encode(raw).decode("ascii") != encoded:
        raise ValueError("Noncanonical public key encoding")
    if len(raw) != 42 or raw[:10] != bytes.fromhex("12060801100118021a20"):
        raise ValueError("Unsupported HPKE public key parameters")
    public_key = x25519.X25519PublicKey.from_public_bytes(raw[10:])
    # OpenSSL rejects low-order points that produce an all-zero shared secret.
    x25519.X25519PrivateKey.generate().exchange(public_key)
