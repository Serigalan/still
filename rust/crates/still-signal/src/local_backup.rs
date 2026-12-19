//! Signal's on-device backup folder, as Signal-Android writes and restores it.
//!
//! ```text
//! SignalBackups/
//!   signal-backup-2026-12-19-03-00-00/
//!     metadata   Metadata proto: the backup ID, encrypted with a key from the recovery key
//!     main       the message archive, the same format as a link-and-sync transfer
//!     files      the media names this snapshot uses, as length-prefixed FilesFrame protos
//!   files/
//!     3f/3f…     one encrypted file per attachment, shared by all snapshots
//! ```
//!
//! Every key comes from the account's recovery key (the account entropy pool), so a backup can
//! be read again with those 64 characters alone. See `LocalBackup.proto` in libsignal.

use hkdf::Hkdf;
use libsignal_account_keys::{AccountEntropyPool, BackupKey};
use libsignal_core::Aci;
use prost::Message as _;
use sha2::{Digest as _, Sha256};
use signal_crypto::Aes256Ctr32;
use zeroize::Zeroizing;

use crate::backup::{BackupArchiveSecrets, derive_backup_secrets_for_id};
use crate::cdn::{encrypt_attachment_with_key, open_attachment};
use crate::{Result, SignalError};

/// The metadata version Signal-Android writes and reads.
pub const METADATA_VERSION: u32 = 1;
pub const MAIN_DIRECTORY: &str = "SignalBackups";
pub const SNAPSHOT_PREFIX: &str = "signal-backup";

/// `signal.backup.local.Metadata`.
#[derive(Clone, PartialEq, prost::Message)]
pub struct Metadata {
    #[prost(uint32, tag = "1")]
    pub version: u32,
    #[prost(message, optional, tag = "2")]
    pub backup_id: Option<EncryptedBackupId>,
}

/// `signal.backup.local.Metadata.EncryptedBackupId`.
#[derive(Clone, PartialEq, prost::Message)]
pub struct EncryptedBackupId {
    #[prost(bytes = "vec", tag = "1")]
    pub iv: Vec<u8>,
    #[prost(bytes = "vec", tag = "2")]
    pub encrypted_id: Vec<u8>,
}

/// `signal.backup.local.FilesFrame`: its one-field oneof has the wire form of a string field.
#[derive(Clone, PartialEq, prost::Message)]
pub struct FilesFrame {
    #[prost(string, optional, tag = "1")]
    pub media_name: Option<String>,
}

/// The backup key, from the account's recovery key.
pub struct LocalBackupKey(Zeroizing<[u8; 32]>);

impl LocalBackupKey {
    pub fn from_pool(pool: &AccountEntropyPool) -> Self {
        Self(Zeroizing::new(
            BackupKey::derive_from_account_entropy_pool(pool).0,
        ))
    }

    /// Reads a recovery key as people write it down: spaces, dashes and case do not matter.
    pub fn parse(recovery_key: &str) -> Option<Self> {
        parse_recovery_key(recovery_key).map(|pool| Self::from_pool(&pool))
    }

    /// The key bytes, as [`crate::backup::derive_history_backup_secrets`] takes them.
    pub fn bytes(&self) -> [u8; 32] {
        *self.0
    }

    fn backup_key(&self) -> BackupKey {
        BackupKey(*self.0)
    }

    pub fn backup_id(&self, aci: &Aci) -> [u8; 16] {
        self.backup_key().derive_backup_id(aci).0
    }

    /// The keys of the `main` archive with this backup ID.
    pub fn secrets(&self, backup_id: [u8; 16]) -> BackupArchiveSecrets {
        derive_backup_secrets_for_id(*self.0, backup_id)
    }

    /// The `metadata` file of a new snapshot.
    pub fn metadata(&self, aci: &Aci) -> Vec<u8> {
        let mut iv = [0u8; 12];
        rand::RngCore::fill_bytes(&mut rand::rng(), &mut iv);
        let mut id = self.backup_id(aci).to_vec();
        self.metadata_cipher(&iv).process(&mut id);
        Metadata {
            version: METADATA_VERSION,
            backup_id: Some(EncryptedBackupId {
                iv: iv.to_vec(),
                encrypted_id: id,
            }),
        }
        .encode_to_vec()
    }

    /// The backup ID a `metadata` file holds. A wrong key gives a wrong ID, which the archive's
    /// MAC then refuses: the ID carries no check of its own.
    pub fn backup_id_from_metadata(&self, metadata: &[u8]) -> Result<[u8; 16]> {
        let parsed = Metadata::decode(metadata)
            .map_err(|_| SignalError::Crypto("local backup metadata unreadable"))?;
        if parsed.version > METADATA_VERSION {
            return Err(SignalError::Crypto("local backup from a newer version"));
        }
        let enc = parsed.backup_id.ok_or(SignalError::Crypto(
            "local backup metadata has no backup ID",
        ))?;
        if enc.iv.len() != 12 || enc.encrypted_id.len() != 16 {
            return Err(SignalError::Crypto("local backup metadata malformed"));
        }
        let mut id = enc.encrypted_id;
        self.metadata_cipher(&enc.iv).process(&mut id);
        Ok(id.try_into().expect("16 bytes"))
    }

    fn metadata_cipher(&self, iv: &[u8]) -> Aes256Ctr32 {
        let key = Zeroizing::new(self.backup_key().derive_local_backup_metadata_key());
        Aes256Ctr32::from_key(&*key, iv, 0).expect("32-byte key and 12-byte nonce")
    }

    /// The key a media file is encrypted with. It depends on the file's content only, so a file
    /// already in the backup folder is found again and not written twice.
    pub fn media_key(&self, plaintext_hash: &[u8; 32]) -> Zeroizing<[u8; 64]> {
        let mut key = Zeroizing::new([0u8; 64]);
        Hkdf::<Sha256>::new(Some(plaintext_hash), &*self.0)
            .expand(b"20261219_LOCAL_BACKUP_MEDIA_KEY", &mut *key)
            .expect("64 bytes valid");
        key
    }
}

/// Parses a recovery key leniently, like libsignal's own backup tools.
pub fn parse_recovery_key(input: &str) -> Option<AccountEntropyPool> {
    let clean: String = input
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .map(|c| match c {
            '#' => 'o',
            '=' => '0',
            c => c.to_ascii_lowercase(),
        })
        .collect();
    clean.parse().ok()
}

/// The recovery key in groups of four, as Signal shows it.
pub fn format_recovery_key(pool: &str) -> String {
    pool.chars()
        .collect::<Vec<_>>()
        .chunks(4)
        .map(|c| c.iter().collect::<String>())
        .collect::<Vec<_>>()
        .join(" ")
}

/// A media file's name: `hex(sha256(plaintextHash || localKey))`.
pub fn media_name(plaintext_hash: &[u8; 32], local_key: &[u8; 64]) -> String {
    let mut h = Sha256::new();
    h.update(plaintext_hash);
    h.update(local_key);
    hex::encode(h.finalize())
}

/// The folder below `files/` a media file goes in.
pub fn media_folder(name: &str) -> &str {
    name.get(..2).unwrap_or("00")
}

/// One attachment as a local backup holds it.
pub struct LocalMedia {
    pub plaintext_hash: [u8; 32],
    pub local_key: Zeroizing<[u8; 64]>,
    pub name: String,
}

impl LocalMedia {
    pub fn of(key: &LocalBackupKey, plaintext: &[u8]) -> Self {
        let plaintext_hash: [u8; 32] = Sha256::digest(plaintext).into();
        let local_key = key.media_key(&plaintext_hash);
        let name = media_name(&plaintext_hash, &local_key);
        Self {
            plaintext_hash,
            local_key,
            name,
        }
    }

    /// The encrypted file, padded like any Signal attachment.
    pub fn encrypt(&self, plaintext: &[u8]) -> Result<Vec<u8>> {
        encrypt_attachment_with_key(plaintext, &self.local_key)
    }
}

/// Opens a media file of a local backup and checks it is the one the archive names.
pub fn open_media(
    wire: &[u8],
    local_key: &[u8],
    size: usize,
    plaintext_hash: &[u8],
) -> Result<Zeroizing<Vec<u8>>> {
    let mut plain = open_attachment(wire, local_key, None)?;
    if size > plain.len() {
        return Err(SignalError::Crypto(
            "local backup media shorter than its size",
        ));
    }
    plain.truncate(size);
    let hash = Sha256::digest(&*plain);
    if hash.as_slice() != plaintext_hash {
        return Err(SignalError::Crypto("local backup media hash mismatch"));
    }
    Ok(plain)
}

/// The `files` list of a snapshot.
pub fn files_list<'a>(names: impl IntoIterator<Item = &'a str>) -> Vec<u8> {
    let mut out = Vec::new();
    for name in names {
        FilesFrame {
            media_name: Some(name.to_owned()),
        }
        .encode_length_delimited(&mut out)
        .expect("a Vec grows");
    }
    out
}

/// Reads a snapshot's `files` list; stops at the first damaged entry.
pub fn parse_files_list(mut bytes: &[u8]) -> Vec<String> {
    let mut names = Vec::new();
    while !bytes.is_empty() {
        let Ok(frame) = FilesFrame::decode_length_delimited(&mut bytes) else {
            break;
        };
        if let Some(name) = frame.media_name {
            names.push(name);
        }
    }
    names
}

/// A snapshot's folder name for a time in milliseconds, in UTC like Signal-Android.
pub fn snapshot_name(now_ms: u64) -> String {
    let secs = (now_ms / 1000) as i64;
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    format!(
        "{SNAPSHOT_PREFIX}-{y:04}-{m:02}-{d:02}-{:02}-{:02}-{:02}",
        rem / 3600,
        (rem / 60) % 60,
        rem % 60
    )
}

/// The time a snapshot's folder name gives, in milliseconds; `None` for other names.
pub fn snapshot_time(name: &str) -> Option<u64> {
    let rest = name.strip_prefix(SNAPSHOT_PREFIX)?.strip_prefix('-')?;
    let parts: Vec<i64> = rest
        .split('-')
        .map(|p| p.parse().ok())
        .collect::<Option<_>>()?;
    let [y, m, d, h, min, s] = parts.as_slice() else {
        return None;
    };
    if !(1..=12).contains(m) || !(1..=31).contains(d) || *h > 23 || *min > 59 || *s > 59 {
        return None;
    }
    let days = days_from_civil(*y, *m as u32, *d as u32);
    u64::try_from((days * 86_400 + h * 3600 + min * 60 + s) * 1000).ok()
}

// Howard Hinnant's civil calendar conversions.
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    let y = yoe + era * 400 + i64::from(m <= 2);
    (y, m, d)
}

fn days_from_civil(y: i64, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y.rem_euclid(400);
    let mp = i64::from((m + 9) % 12);
    let doy = (153 * mp + 2) / 5 + i64::from(d) - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

#[cfg(test)]
mod tests {
    use super::*;

    const POOL: &str = "dtjs858asj6tv0jzsqrsmj0ubp335pisj98e9ssnss8myoc08drhtcktyawvx45l";

    #[test]
    fn metadata_gives_the_backup_id_back() {
        let key = LocalBackupKey::parse(POOL).unwrap();
        let aci = Aci::from_uuid_bytes([7; 16]);
        let meta = key.metadata(&aci);
        assert_eq!(
            key.backup_id_from_metadata(&meta).unwrap(),
            key.backup_id(&aci)
        );

        // Another key reads some other ID; the archive's MAC then refuses it.
        let other = LocalBackupKey::parse(&POOL.replace('d', "e")).unwrap();
        assert_ne!(
            other.backup_id_from_metadata(&meta).unwrap(),
            key.backup_id(&aci)
        );
    }

    #[test]
    fn the_secrets_are_those_of_a_transfer_with_the_backup_key() {
        let key = LocalBackupKey::parse(POOL).unwrap();
        let aci = Aci::from_uuid_bytes([7; 16]);
        let a = key.secrets(key.backup_id(&aci));
        let b = crate::backup::derive_history_backup_secrets(key.bytes(), aci);
        assert_eq!(*a.hmac_key, *b.hmac_key);
        assert_eq!(*a.aes_key, *b.aes_key);
    }

    #[test]
    fn a_recovery_key_is_read_as_written_down() {
        let shown = format_recovery_key(POOL);
        assert_eq!(&shown[..9], "dtjs 858a");
        assert!(parse_recovery_key(&shown.to_uppercase()).is_some());
        assert!(parse_recovery_key("dtjs").is_none());
    }

    #[test]
    fn media_round_trip_and_stable_names() {
        let key = LocalBackupKey::parse(POOL).unwrap();
        let plain = b"a picture".to_vec();
        let media = LocalMedia::of(&key, &plain);
        assert_eq!(media.name, LocalMedia::of(&key, &plain).name);
        assert_eq!(media.name.len(), 64);
        let wire = media.encrypt(&plain).unwrap();
        let back =
            open_media(&wire, &*media.local_key, plain.len(), &media.plaintext_hash).unwrap();
        assert_eq!(&*back, &plain);
        assert!(open_media(&wire, &*media.local_key, plain.len(), &[0; 32]).is_err());
    }

    #[test]
    fn files_list_round_trip() {
        let bytes = files_list(["aa11", "bb22"]);
        assert_eq!(parse_files_list(&bytes), vec!["aa11", "bb22"]);
        assert!(parse_files_list(&[]).is_empty());
    }

    #[test]
    fn snapshot_names_like_signal() {
        // 2026-12-19 03:04:05 UTC
        let ms = 1_797_649_445_000;
        let name = snapshot_name(ms);
        assert_eq!(name, "signal-backup-2026-12-19-03-04-05");
        assert_eq!(snapshot_time(&name), Some(ms));
        assert_eq!(snapshot_time("signal-backup-2026-12-19-03-04-05-tmp"), None);
        assert_eq!(snapshot_time("other"), None);
    }
}
