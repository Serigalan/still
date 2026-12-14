//! Link-and-sync message history backup archive crypto & varint frame reader.
//!
//! Exact Rust equivalent of `HistoryArchive` + `Proto` in Kotlin `HistoryImport.kt` and
//! `libsignal-message-backup/src/key.rs`:
//! - HKDF-SHA256 derivation of `(hmac_key, aes_key)` from `(ephemeral_key, aci)`
//! - Constant-time trailing HMAC-SHA256 verification
//! - AES-256-CBC decryption + gzip decompression (pure Rust `flate2`)
//! - Lightweight generic protobuf wire reader (`RawProto`) for backup `Frame` records.

use std::collections::HashMap;
use std::io::{Cursor, Read};

use flate2::read::GzDecoder;
use hkdf::Hkdf;
use hmac::{Hmac, KeyInit as _, Mac as _};
use libsignal_account_keys::BackupKey;
use libsignal_core::Aci;
use sha2::Sha256;
use signal_crypto::{aes_256_cbc_decrypt, aes_256_cbc_encrypt};
use subtle::ConstantTimeEq as _;
use zeroize::Zeroizing;

use crate::{Result, SignalError};

type HmacSha256 = Hmac<Sha256>;

const IV_LEN: usize = 16;
const MAC_LEN: usize = 32;
const MAX_FRAME_BYTES: usize = 25 * 1024 * 1024;
const BACKUP_ENC_DST: &[u8] = b"20241007_SIGNAL_BACKUP_ENCRYPT_MESSAGE_BACKUP:";

/// Owned zeroizing byte buffer usable with [`std::io::Cursor`].
pub struct ZeroizingBytes(Zeroizing<Vec<u8>>);

impl AsRef<[u8]> for ZeroizingBytes {
    fn as_ref(&self) -> &[u8] {
        self.0.as_slice()
    }
}

/// Streaming gunzip reader over an HMAC-verified, AES-256-CBC-decrypted Signal backup archive.
pub type VerifiedBackupReader = GzDecoder<Cursor<ZeroizingBytes>>;

/// Derived `(hmac_key, aes_key)` for a link-and-sync message backup archive.
pub struct BackupArchiveSecrets {
    pub hmac_key: Zeroizing<[u8; 32]>,
    pub aes_key: Zeroizing<[u8; 32]>,
}

/// Derives `(hmac_key, aes_key)` matching Signal's `MessageBackupKey::derive(&BackupKey(key), &id, None)`.
pub fn derive_history_backup_secrets(ephemeral_key: [u8; 32], aci: Aci) -> BackupArchiveSecrets {
    let backup_key = BackupKey::<1>(ephemeral_key);
    let backup_id = backup_key.derive_backup_id(&aci);

    let mut full = Zeroizing::new([0u8; 64]);
    let mut info = Vec::with_capacity(BACKUP_ENC_DST.len() + backup_id.0.len());
    info.extend_from_slice(BACKUP_ENC_DST);
    info.extend_from_slice(&backup_id.0);

    Hkdf::<Sha256>::new(None, &backup_key.0)
        .expand(&info, &mut *full)
        .expect("64 bytes valid");

    let mut hmac_key = Zeroizing::new([0u8; 32]);
    let mut aes_key = Zeroizing::new([0u8; 32]);
    hmac_key.copy_from_slice(&full[..32]);
    aes_key.copy_from_slice(&full[32..64]);
    BackupArchiveSecrets { hmac_key, aes_key }
}

/// Verifies trailing HMAC-SHA256 and AES-256-CBC decrypts a Signal backup archive, returning a
/// streaming gzip reader over varint-length-prefixed protobuf frames.
///
/// Uses single-member [`GzDecoder`], which stops cleanly at the gzip trailer and ignores any
/// trailing zero padding appended by Signal's `PaddedGzipOutputStream`.
pub fn open_verified_backup_reader(
    archive: &[u8],
    secrets: &BackupArchiveSecrets,
) -> Result<VerifiedBackupReader> {
    if archive.len() < IV_LEN + MAC_LEN {
        return Err(SignalError::Crypto("backup archive too short"));
    }
    let body_end = archive.len() - MAC_LEN;
    let body = &archive[..body_end];
    let their_mac = &archive[body_end..];

    let mut mac = HmacSha256::new_from_slice(&*secrets.hmac_key).expect("valid key");
    mac.update(body);
    let expected_mac = mac.finalize().into_bytes();
    if their_mac.ct_eq(expected_mac.as_slice()).unwrap_u8() != 1 {
        return Err(SignalError::Crypto("backup archive HMAC check failed"));
    }

    let iv: [u8; IV_LEN] = body[..IV_LEN].try_into().expect("16 bytes");
    let ct = &body[IV_LEN..];
    let gzipped = Zeroizing::new(
        aes_256_cbc_decrypt(ct, &*secrets.aes_key, &iv)
            .map_err(|_| SignalError::Crypto("backup archive AES-CBC decrypt failed"))?,
    );

    Ok(GzDecoder::new(Cursor::new(ZeroizingBytes(gzipped))))
}

/// Verifies trailing HMAC-SHA256, AES-256-CBC decrypts, and gunzips a Signal backup archive
/// into a stream of varint-length-prefixed protobuf records.
pub fn verify_and_decompress_backup(
    archive: &[u8],
    secrets: &BackupArchiveSecrets,
) -> Result<Zeroizing<Vec<u8>>> {
    let mut decoder = open_verified_backup_reader(archive, secrets)?;
    let mut plain = Zeroizing::new(Vec::new());
    decoder
        .read_to_end(&mut plain)
        .map_err(|_| SignalError::Crypto("backup archive gzip decode failed"))?;
    Ok(plain)
}

/// Encrypts a sequence of raw protobuf frames into Signal's backup archive format (for tests).
pub fn encrypt_backup_frames(
    frames: &[Vec<u8>],
    secrets: &BackupArchiveSecrets,
) -> Result<Vec<u8>> {
    use flate2::Compression;
    use flate2::write::GzEncoder;
    use std::io::Write as _;

    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    for frame in frames {
        write_varint(&mut encoder, frame.len() as u64)
            .map_err(|_| SignalError::Crypto("write backup varint failed"))?;
        encoder
            .write_all(frame)
            .map_err(|_| SignalError::Crypto("write backup frame failed"))?;
    }
    let gzipped = encoder
        .finish()
        .map_err(|_| SignalError::Crypto("finish backup gzip failed"))?;

    let mut iv = [0u8; IV_LEN];
    rand::RngCore::fill_bytes(&mut rand::rng(), &mut iv);
    let ct = aes_256_cbc_encrypt(&gzipped, &*secrets.aes_key, &iv)
        .map_err(|_| SignalError::Crypto("backup AES-CBC encrypt failed"))?;

    let mut out = Vec::with_capacity(IV_LEN + ct.len() + MAC_LEN);
    out.extend_from_slice(&iv);
    out.extend_from_slice(&ct);

    let mut mac = HmacSha256::new_from_slice(&*secrets.hmac_key).expect("valid key");
    mac.update(&out);
    out.extend_from_slice(&mac.finalize().into_bytes());
    Ok(out)
}

fn write_varint(w: &mut impl std::io::Write, mut v: u64) -> std::io::Result<()> {
    loop {
        let mut byte = (v & 0x7f) as u8;
        v >>= 7;
        if v != 0 {
            byte |= 0x80;
        }
        w.write_all(&[byte])?;
        if v == 0 {
            return Ok(());
        }
    }
}

/// Reads the next varint-length-prefixed frame from a decompressed backup stream.
pub fn read_next_backup_frame<R: Read>(reader: &mut R) -> Result<Option<Vec<u8>>> {
    let mut len: usize = 0;
    let mut shift: u32 = 0;
    let mut byte = [0u8; 1];
    loop {
        let n = reader
            .read(&mut byte)
            .map_err(|_| SignalError::Crypto("backup stream io error"))?;
        if n == 0 {
            return if shift == 0 {
                Ok(None)
            } else {
                Err(SignalError::Crypto("unexpected EOF in backup varint"))
            };
        }
        let b = byte[0];
        if shift >= 28 {
            return Err(SignalError::Crypto("backup frame length overflow"));
        }
        len |= ((b & 0x7f) as usize) << shift;
        if b & 0x80 == 0 {
            break;
        }
        shift += 7;
    }
    if len > MAX_FRAME_BYTES {
        return Err(SignalError::Crypto("backup frame exceeds maximum size"));
    }
    let mut buf = vec![0u8; len];
    reader
        .read_exact(&mut buf)
        .map_err(|_| SignalError::Crypto("truncated backup frame"))?;
    Ok(Some(buf))
}

/// Minimal schema-less protobuf wire reader (exact Rust port of `Proto` in `HistoryImport.kt`).
#[derive(Debug, Clone)]
pub struct RawProto {
    fields: HashMap<u32, Vec<WireVal>>,
}

#[derive(Debug, Clone)]
enum WireVal {
    Varint(u64),
    Bytes(Vec<u8>),
    Fixed,
}

impl RawProto {
    pub fn parse(bytes: &[u8]) -> Result<Self> {
        let mut fields: HashMap<u32, Vec<WireVal>> = HashMap::new();
        let mut at = 0usize;

        let read_varint = |at: &mut usize| -> Result<u64> {
            let mut result = 0u64;
            let mut shift = 0u32;
            loop {
                if *at >= bytes.len() || shift >= 64 {
                    return Err(SignalError::Crypto("truncated protobuf varint"));
                }
                let b = bytes[*at];
                *at += 1;
                result |= ((b & 0x7f) as u64) << shift;
                if b & 0x80 == 0 {
                    return Ok(result);
                }
                shift += 7;
            }
        };

        while at < bytes.len() {
            let tag = read_varint(&mut at)?;
            let number = (tag >> 3) as u32;
            let wire_type = (tag & 7) as u8;
            let val = match wire_type {
                0 => WireVal::Varint(read_varint(&mut at)?),
                1 => {
                    if at + 8 > bytes.len() {
                        return Err(SignalError::Crypto("truncated fixed64"));
                    }
                    at += 8;
                    WireVal::Fixed
                }
                2 => {
                    let len = read_varint(&mut at)? as usize;
                    if at.checked_add(len).is_none_or(|end| end > bytes.len()) {
                        return Err(SignalError::Crypto("truncated length-delimited field"));
                    }
                    let slice = bytes[at..at + len].to_vec();
                    at += len;
                    WireVal::Bytes(slice)
                }
                5 => {
                    if at + 4 > bytes.len() {
                        return Err(SignalError::Crypto("truncated fixed32"));
                    }
                    at += 4;
                    WireVal::Fixed
                }
                _ => return Err(SignalError::Crypto("unsupported protobuf wire type")),
            };
            fields.entry(number).or_default().push(val);
        }

        Ok(Self { fields })
    }

    pub fn has(&self, field: u32) -> bool {
        self.fields.contains_key(&field)
    }

    pub fn u64(&self, field: u32) -> Option<u64> {
        self.fields.get(&field)?.last().and_then(|v| match v {
            WireVal::Varint(n) => Some(*n),
            _ => None,
        })
    }

    pub fn i64(&self, field: u32) -> Option<i64> {
        self.u64(field).map(|v| v as i64)
    }

    pub fn bytes(&self, field: u32) -> Option<&[u8]> {
        self.fields.get(&field)?.last().and_then(|v| match v {
            WireVal::Bytes(b) => Some(b.as_slice()),
            _ => None,
        })
    }

    pub fn string(&self, field: u32) -> Option<String> {
        let b = self.bytes(field)?;
        std::str::from_utf8(b).ok().map(ToOwned::to_owned)
    }

    pub fn message(&self, field: u32) -> Option<RawProto> {
        let b = self.bytes(field)?;
        RawProto::parse(b).ok()
    }

    pub fn messages(&self, field: u32) -> Vec<RawProto> {
        self.fields
            .get(&field)
            .map(|vals| {
                vals.iter()
                    .filter_map(|v| match v {
                        WireVal::Bytes(b) => RawProto::parse(b).ok(),
                        _ => None,
                    })
                    .collect()
            })
            .unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backup_archive_crypto_and_raw_proto_roundtrip() {
        let aci = Aci::from_uuid_bytes([0x42; 16]);
        let secrets = derive_history_backup_secrets([0x7A; 32], aci);

        // Simple protobuf: field 1 varint = 123, field 2 string = "hello"
        let frame1 = vec![0x08, 123, 0x12, 5, b'h', b'e', b'l', b'l', b'o'];
        let frame2 = vec![0x08, 42];
        let encrypted = encrypt_backup_frames(&[frame1.clone(), frame2.clone()], &secrets).unwrap();

        let plain = verify_and_decompress_backup(&encrypted, &secrets).unwrap();
        let mut cursor = Cursor::new(plain.as_slice());
        let f1 = read_next_backup_frame(&mut cursor).unwrap().unwrap();
        let f2 = read_next_backup_frame(&mut cursor).unwrap().unwrap();
        assert!(read_next_backup_frame(&mut cursor).unwrap().is_none());
        assert_eq!(f1, frame1);
        assert_eq!(f2, frame2);

        let parsed = RawProto::parse(&f1).unwrap();
        assert_eq!(parsed.u64(1), Some(123));
        assert_eq!(parsed.string(2).as_deref(), Some("hello"));

        // Tampering rejected by HMAC check.
        let mut tampered = encrypted;
        tampered[20] ^= 0x80;
        assert!(verify_and_decompress_backup(&tampered, &secrets).is_err());
    }

    #[test]
    fn padded_full_flush_backup_archive_streams_cleanly() {
        use flate2::Compression;
        use flate2::write::GzEncoder;
        use std::io::Write as _;

        let aci = Aci::from_uuid_bytes([0x55; 16]);
        let secrets = derive_history_backup_secrets([0x3C; 32], aci);
        let frame1 = vec![0x08, 1];
        let frame2 = vec![0x08, 2, 0x12, 4, b't', b'e', b's', b't'];
        let frame3 = vec![0x08, 3, 0x12, 2, b'o', b'k'];

        // Mimic Signal-Android PaddedGzipOutputStream: flushed blocks + trailing zero padding.
        let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
        for frame in [&frame1, &frame2, &frame3] {
            write_varint(&mut encoder, frame.len() as u64).unwrap();
            encoder.write_all(frame).unwrap();
            encoder.flush().unwrap();
        }
        let mut gzipped = encoder.finish().unwrap();
        gzipped.extend_from_slice(&[0u8; 4096]);

        let iv = [0xABu8; IV_LEN];
        let ct = aes_256_cbc_encrypt(&gzipped, &*secrets.aes_key, &iv).unwrap();
        let mut archive = Vec::with_capacity(IV_LEN + ct.len() + MAC_LEN);
        archive.extend_from_slice(&iv);
        archive.extend_from_slice(&ct);
        let mut mac = HmacSha256::new_from_slice(&*secrets.hmac_key).unwrap();
        mac.update(&archive);
        archive.extend_from_slice(&mac.finalize().into_bytes());

        let mut reader = open_verified_backup_reader(&archive, &secrets).unwrap();
        assert_eq!(read_next_backup_frame(&mut reader).unwrap(), Some(frame1));
        assert_eq!(read_next_backup_frame(&mut reader).unwrap(), Some(frame2));
        assert_eq!(read_next_backup_frame(&mut reader).unwrap(), Some(frame3));
        assert_eq!(read_next_backup_frame(&mut reader).unwrap(), None);
    }

    #[test]
    fn matches_libsignal_message_backup_key_test_vector() {
        // Known vector from libsignal/rust/message-backup/src/key.rs (`message_backup_key_legacy`).
        let aep: libsignal_account_keys::AccountEntropyPool =
            "dtjs858asj6tv0jzsqrsmj0ubp335pisj98e9ssnss8myoc08drhtcktyawvx45l"
                .parse()
                .unwrap();
        let backup_key = BackupKey::derive_from_account_entropy_pool(&aep);
        let aci_bytes: [u8; 16] = hex::decode("659aa5f4a28dfcc11ea1b997537a3d95")
            .unwrap()
            .try_into()
            .unwrap();
        let aci = Aci::from_uuid_bytes(aci_bytes);

        let secrets = derive_history_backup_secrets(backup_key.0, aci);
        assert_eq!(
            hex::encode(*secrets.hmac_key),
            "f425e22a607c529717e1e1b29f9fe139f9d1c7e7d01e371c7753c544a3026649"
        );
        assert_eq!(
            hex::encode(*secrets.aes_key),
            "e143f4ad5668d8bfed2f88562f0693f53bda2c0e55c9d71730f30e24695fd6df"
        );
    }
}
