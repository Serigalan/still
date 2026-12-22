//! Signal's Secure Backups: one encrypted message archive per account on Signal's backup CDN.
//!
//! ```text
//! as the account    PUT  /v1/archives/backupid     commits to a blinded backup ID, once
//!                   GET  /v1/archives/auth         credentials, one for each of the next days
//! anonymously       PUT  /v1/archives/keys         the key that signs each request, once
//!                   GET  /v1/archives              where the archive is on the CDN
//!                   GET  /v1/archives/auth/svrb    credentials for the enclave
//!                   GET  /v1/archives/auth/read    credentials for reading from the CDN
//!                   GET  /v1/archives/upload/form  where a new archive goes
//!                   POST /v1/archives              keeps the archive for another 30 days
//!                   DELETE /v1/archives            removes it
//! ```
//!
//! The anonymous requests carry a zero-knowledge credential, so that Signal does not learn whose
//! backup it is. The archive is encrypted with a key from the account's recovery key and a token
//! that Signal's enclave (SVR-B) keeps for the newest archive only: whoever gets hold of the
//! recovery key cannot open older ones.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::Duration;

use async_trait::async_trait;
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD as BASE64;
use bytes::Bytes;
use http::{HeaderMap, HeaderName, HeaderValue, Method, StatusCode};
use libsignal_account_keys::{AccountEntropyPool, BackupKey};
use libsignal_core::Aci;
use libsignal_core::curve::PrivateKey;
use libsignal_net::auth::Auth as SvrAuth;
use libsignal_net::chat::ChatConnection;
use libsignal_net::svrb;
pub use libsignal_net::svrb::{
    BackupFileMetadataRef, BackupPreviousSecretData, BackupPreviousSecretDataRef,
    BackupRestoreResponse, BackupStoreResponse, Error as TokenError,
};
use serde::{Deserialize, Serialize};
use zkgroup::Timestamp;
use zkgroup::backups::{
    BackupAuthCredential, BackupAuthCredentialRequestContext, BackupAuthCredentialResponse,
    BackupCredentialType,
};
use zkgroup::generic_server_params::GenericServerPublicParams;

use crate::backup::{CLOUD_HEADER_BYTES, split_cloud_backup};
use crate::cdn::{encode_path_segment, retry_after_from_headers, upload_to_form};
use crate::env::{cdn_host, generic_server_public_params};
use crate::transport::{HttpReply, SignalTransport};
use crate::{Result, SignalError};

/// The account record's name for backups without paid media, `BackupLevel.FREE` in zkgroup.
pub const FREE_TIER: u64 = 200;
/// Signal issues credentials for at most this many days at once.
const CREDENTIAL_DAYS: u64 = 7;
pub const DAY_SECS: u64 = 24 * 60 * 60;
/// The largest archive read back into memory.
const MAX_ARCHIVE_BYTES: usize = 256 * 1024 * 1024;

const ZK_AUTH: HeaderName = HeaderName::from_static("x-signal-zk-auth");
const ZK_AUTH_SIGNATURE: HeaderName = HeaderName::from_static("x-signal-zk-auth-signature");

/// Which connection a request goes over.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Caller {
    Account,
    /// Signal must not learn which account asks.
    Anonymous,
}

/// Where an archive is to be uploaded, as Signal says.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupUploadForm {
    pub cdn: u32,
    pub headers: HashMap<String, String>,
    pub signed_upload_location: String,
}

/// What backups need of Signal: requests, the CDN, and the enclave with the tokens.
#[async_trait]
pub trait BackupServer: Send + Sync {
    fn public_params(&self) -> Result<GenericServerPublicParams>;

    async fn request(
        &self,
        caller: Caller,
        method: Method,
        path: &str,
        headers: HeaderMap,
        body: Option<Bytes>,
    ) -> Result<HttpReply>;

    async fn upload(&self, form: &BackupUploadForm, archive: Bytes) -> Result<()>;

    async fn download(&self, cdn: u32, path: &str, headers: HeaderMap) -> Result<HttpReply>;

    /// The secret to begin with where no backup exists yet.
    fn first_secret(&self, key: &BackupKey) -> BackupPreviousSecretData;

    async fn store_token(
        &self,
        auth: &SvrAuth,
        key: &BackupKey,
        secret: &[u8],
    ) -> std::result::Result<BackupStoreResponse, TokenError>;

    async fn restore_token(
        &self,
        auth: &SvrAuth,
        key: &BackupKey,
        metadata: &[u8],
    ) -> std::result::Result<BackupRestoreResponse, TokenError>;
}

/// Signal's servers.
pub struct SignalBackupServer {
    pub transport: Arc<SignalTransport>,
    pub account: Arc<ChatConnection>,
    pub anonymous: Arc<ChatConnection>,
}

#[async_trait]
impl BackupServer for SignalBackupServer {
    fn public_params(&self) -> Result<GenericServerPublicParams> {
        generic_server_public_params()
    }

    async fn request(
        &self,
        caller: Caller,
        method: Method,
        path: &str,
        headers: HeaderMap,
        body: Option<Bytes>,
    ) -> Result<HttpReply> {
        let connection = match caller {
            Caller::Account => &self.account,
            Caller::Anonymous => &self.anonymous,
        };
        let timeout = Duration::from_secs(30);
        SignalTransport::ws_request(connection, method, path, headers, body, timeout).await
    }

    async fn upload(&self, form: &BackupUploadForm, archive: Bytes) -> Result<()> {
        let headers: Vec<(String, String)> = form
            .headers
            .iter()
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect();
        upload_to_form(
            &self.transport,
            form.cdn,
            &headers,
            &form.signed_upload_location,
            archive,
            Duration::from_secs(15 * 60),
        )
        .await
    }

    async fn download(&self, cdn: u32, path: &str, headers: HeaderMap) -> Result<HttpReply> {
        let host = cdn_host(cdn).ok_or(SignalError::Config("unsupported CDN number"))?;
        self.transport
            .https_request_bounded(
                host,
                Method::GET,
                path,
                headers,
                None,
                Duration::from_secs(15 * 60),
                MAX_ARCHIVE_BYTES,
            )
            .await
    }

    fn first_secret(&self, key: &BackupKey) -> BackupPreviousSecretData {
        svrb::create_new_backup_chain(&libsignal_net::env::PROD.svr_b, key)
    }

    async fn store_token(
        &self,
        auth: &SvrAuth,
        key: &BackupKey,
        secret: &[u8],
    ) -> std::result::Result<BackupStoreResponse, TokenError> {
        let (current, previous) = self.transport.svrb_enclaves(auth);
        svrb::store_backup(
            &current,
            &previous,
            key,
            BackupPreviousSecretDataRef(secret),
        )
        .await
    }

    async fn restore_token(
        &self,
        auth: &SvrAuth,
        key: &BackupKey,
        metadata: &[u8],
    ) -> std::result::Result<BackupRestoreResponse, TokenError> {
        let (mut enclaves, previous) = self.transport.svrb_enclaves(auth);
        enclaves.extend(previous);
        svrb::restore_backup(&enclaves, key, BackupFileMetadataRef(metadata)).await
    }
}

/// True when the enclave has no token for this backup and never will have, so that only
/// starting anew helps. Anything else may work another time.
pub fn token_is_lost(e: &TokenError) -> bool {
    matches!(
        e,
        TokenError::RestoreFailed(_)
            | TokenError::DataMissing
            | TokenError::PreviousBackupDataInvalid
            | TokenError::MetadataInvalid(_)
            | TokenError::DecryptionError(_)
    )
}

/// The keys an account's backups are found and opened with.
pub struct BackupKeys {
    pub messages: BackupKey,
    /// Backups of media have an ID of their own. Sotto stores no media, but Signal hands out
    /// credentials only to accounts that committed to both.
    media: BackupKey,
    pub aci: Aci,
}

impl BackupKeys {
    pub fn new(pool: &AccountEntropyPool, media_root: [u8; 32], aci: Aci) -> Self {
        Self {
            messages: BackupKey::derive_from_account_entropy_pool(pool),
            media: BackupKey(media_root),
            aci,
        }
    }

    /// Names the backup of these keys; another recovery key gives another ID.
    pub fn id(&self) -> String {
        hex::encode(self.messages.derive_backup_id(&self.aci).0)
    }

    fn message_context(&self) -> BackupAuthCredentialRequestContext {
        BackupAuthCredentialRequestContext::new(&self.messages, self.aci)
    }
}

/// A credential for the requests of one day.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DayCredential {
    credential: String,
    /// The start of its day, in seconds.
    pub redemption_time: u64,
}

/// Credentials as they are kept between requests; not secret from whoever has the account's keys.
pub fn credentials_to_json(days: &[DayCredential]) -> String {
    serde_json::to_string(days).expect("strings serialize")
}

pub fn credentials_from_json(json: &str) -> Vec<DayCredential> {
    serde_json::from_str(json).unwrap_or_default()
}

/// The right to use the account's backup today.
pub struct Access {
    credential: BackupAuthCredential,
    params: GenericServerPublicParams,
    signing_key: PrivateKey,
}

impl Access {
    /// The headers of one request; each shows the credential anew, so that Signal cannot tell
    /// two requests to be of the same credential.
    fn headers(&self) -> Result<HeaderMap> {
        let mut randomness = [0u8; 32];
        rand::RngCore::fill_bytes(&mut rand::rng(), &mut randomness);
        let presentation = zkgroup::serialize(&self.credential.present(&self.params, randomness));
        let signature = self
            .signing_key
            .calculate_signature(&presentation, &mut rand::rng())?;
        let header = |bytes: &[u8]| {
            HeaderValue::from_str(&BASE64.encode(bytes)).expect("base64 is a header value")
        };
        Ok(HeaderMap::from_iter([
            (ZK_AUTH, header(&presentation)),
            (ZK_AUTH_SIGNATURE, header(&signature)),
        ]))
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CommitIds {
    messages_backup_auth_credential_request: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    media_backup_auth_credential_request: Option<String>,
}

#[derive(Deserialize)]
struct Credentials {
    credentials: CredentialLists,
}

#[derive(Deserialize)]
struct CredentialLists {
    messages: Vec<DayCredential>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PublicKeyBody {
    backup_id_public_key: String,
}

#[derive(Deserialize)]
struct SvrBAuth {
    username: String,
    password: String,
}

#[derive(Deserialize)]
struct ReadAuth {
    headers: HashMap<String, String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct BackupInfo {
    cdn: u32,
    backup_dir: String,
    backup_name: String,
}

/// The requests of one account's backup.
pub struct BackupClient<'a, S: BackupServer> {
    pub server: &'a S,
    pub keys: &'a BackupKeys,
}

impl<S: BackupServer> BackupClient<'_, S> {
    /// Commits the account to the backup ID of its recovery key, which only its main device may.
    /// `media` commits to the media ID too; that is left out where the account has one, since a
    /// change of it would strand media another device has stored.
    pub async fn commit_ids(&self, media: bool) -> Result<()> {
        let encode = |context: BackupAuthCredentialRequestContext| {
            BASE64.encode(zkgroup::serialize(&context.get_request()))
        };
        let body = CommitIds {
            messages_backup_auth_credential_request: encode(self.keys.message_context()),
            media_backup_auth_credential_request: media.then(|| {
                encode(BackupAuthCredentialRequestContext::new(
                    &self.keys.media,
                    self.keys.aci,
                ))
            }),
        };
        self.send(
            Caller::Account,
            Method::PUT,
            "/v1/archives/backupid",
            HeaderMap::new(),
            Some(json(&body)),
        )
        .await?;
        Ok(())
    }

    /// The credentials for `day` (its start in seconds) and those after it; `None` for an account
    /// that has not committed to backup IDs yet.
    pub async fn credentials(&self, day: u64) -> Result<Option<Vec<DayCredential>>> {
        let path = format!(
            "/v1/archives/auth?redemptionStartSeconds={day}&redemptionEndSeconds={}",
            day + (CREDENTIAL_DAYS - 1) * DAY_SECS
        );
        let reply = self
            .send(Caller::Account, Method::GET, &path, HeaderMap::new(), None)
            .await;
        match reply {
            Err(SignalError::HttpStatus { status: 404, .. }) => Ok(None),
            Err(e) => Err(e),
            Ok(reply) => Ok(Some(parse::<Credentials>(&reply)?.credentials.messages)),
        }
    }

    /// Unblinds a credential. Fails if the account is committed to the ID of another key.
    pub fn access(&self, day: &DayCredential) -> Result<Access> {
        let refused = || SignalError::Verification("backup credential");
        let response: BackupAuthCredentialResponse = BASE64
            .decode(&day.credential)
            .ok()
            .and_then(|bytes| zkgroup::deserialize(&bytes).ok())
            .ok_or_else(refused)?;
        let params = self.server.public_params()?;
        let credential = self
            .keys
            .message_context()
            .receive(
                response,
                &params,
                Timestamp::from_epoch_seconds(day.redemption_time),
                BackupCredentialType::Messages,
            )
            .map_err(|_| refused())?;
        Ok(Access {
            credential,
            params,
            signing_key: self.keys.messages.derive_ec_key(&self.keys.aci),
        })
    }

    /// Names the key that signs every further request; needed once for a backup ID.
    pub async fn set_public_key(&self, access: &Access) -> Result<()> {
        let body = PublicKeyBody {
            backup_id_public_key: BASE64.encode(access.signing_key.public_key()?.serialize()),
        };
        self.anonymous(access, Method::PUT, "/v1/archives/keys", Some(json(&body)))
            .await?;
        Ok(())
    }

    /// Credentials for the enclave.
    pub async fn token_auth(&self, access: &Access) -> Result<SvrAuth> {
        let reply = self
            .anonymous(access, Method::GET, "/v1/archives/auth/svrb", None)
            .await?;
        let auth: SvrBAuth = parse(&reply)?;
        Ok(SvrAuth {
            username: auth.username,
            password: auth.password,
        })
    }

    /// Uploads a new archive, which takes the place of the old one.
    pub async fn upload(&self, access: &Access, archive: Bytes) -> Result<()> {
        let path = format!("/v1/archives/upload/form?uploadLength={}", archive.len());
        let reply = self.anonymous(access, Method::GET, &path, None).await?;
        let form: BackupUploadForm = parse(&reply)?;
        self.server.upload(&form, archive).await
    }

    /// The metadata of the archive on the CDN, for the enclave. `None` where there is no archive,
    /// or one without metadata.
    pub async fn stored_metadata(&self, access: &Access) -> Result<Option<Vec<u8>>> {
        let Some(start) = self.read(access, Some(CLOUD_HEADER_BYTES)).await? else {
            return Ok(None);
        };
        Ok(split_cloud_backup(&start)?.map(|(metadata, _)| metadata.to_vec()))
    }

    /// The archive on the CDN; `None` where there is none.
    pub async fn stored_archive(&self, access: &Access) -> Result<Option<Bytes>> {
        self.read(access, None).await
    }

    async fn read(&self, access: &Access, first: Option<usize>) -> Result<Option<Bytes>> {
        let info: BackupInfo = parse(
            &self
                .anonymous(access, Method::GET, "/v1/archives", None)
                .await?,
        )?;
        let path = format!("/v1/archives/auth/read?cdn={}", info.cdn);
        let auth: ReadAuth = parse(&self.anonymous(access, Method::GET, &path, None).await?)?;
        let mut headers = HeaderMap::new();
        for (name, value) in &auth.headers {
            if let (Ok(name), Ok(value)) = (
                HeaderName::try_from(name.as_str()),
                HeaderValue::from_str(value),
            ) {
                headers.insert(name, value);
            }
        }
        if let Some(bytes) = first {
            let range = format!("bytes=0-{}", bytes - 1);
            let range = HeaderValue::from_str(&range).expect("a range is a header value");
            headers.insert(http::header::RANGE, range);
        }
        let path = format!(
            "/backups/{}/{}",
            encode_path_segment(&info.backup_dir),
            encode_path_segment(&info.backup_name)
        );
        let reply = self.server.download(info.cdn, &path, headers).await?;
        // The place has a name before anything is stored there.
        if reply.status == StatusCode::NOT_FOUND {
            return Ok(None);
        }
        let mut body = check(reply, "/backups/{dir}/{name}")?.body;
        if let Some(bytes) = first {
            body.truncate(bytes);
        }
        Ok(Some(body))
    }

    /// Keeps the archive; one that is neither replaced nor refreshed for 30 days may be removed.
    pub async fn refresh(&self, access: &Access) -> Result<()> {
        self.anonymous(access, Method::POST, "/v1/archives", None)
            .await?;
        Ok(())
    }

    /// Removes the archive and the public key with it.
    pub async fn delete(&self, access: &Access) -> Result<()> {
        self.anonymous(access, Method::DELETE, "/v1/archives", None)
            .await?;
        Ok(())
    }

    async fn anonymous(
        &self,
        access: &Access,
        method: Method,
        path: &str,
        body: Option<Bytes>,
    ) -> Result<HttpReply> {
        self.send(Caller::Anonymous, method, path, access.headers()?, body)
            .await
    }

    async fn send(
        &self,
        caller: Caller,
        method: Method,
        path: &str,
        mut headers: HeaderMap,
        body: Option<Bytes>,
    ) -> Result<HttpReply> {
        if body.is_some() {
            headers.insert(
                http::header::CONTENT_TYPE,
                HeaderValue::from_static("application/json"),
            );
        }
        let reply = self
            .server
            .request(caller, method, path, headers, body)
            .await?;
        check(reply, "/v1/archives")
    }
}

fn check(reply: HttpReply, endpoint: &'static str) -> Result<HttpReply> {
    if reply.status == StatusCode::TOO_MANY_REQUESTS {
        return Err(SignalError::RateLimited(retry_after_from_headers(
            &reply.headers,
        )));
    }
    reply.ensure_success(endpoint)
}

fn json(body: &impl Serialize) -> Bytes {
    Bytes::from(serde_json::to_vec(body).expect("strings serialize"))
}

fn parse<T: serde::de::DeserializeOwned>(reply: &HttpReply) -> Result<T> {
    serde_json::from_slice(&reply.body)
        .map_err(|e| SignalError::Transport(format!("backup reply unreadable: {e}")))
}
