//! The account's own profile and username, written so the account's other devices follow.

use libsignal_net::chat::ChatConnection;
use still_signal::SignalError;
use still_signal::directory::{StorageKey, fetch_storage_auth};
use still_signal::profile::{
    OwnProfile, UsernameProblem, delete_username, fetch_own_profile, set_username,
    username_candidates, write_own_profile,
};
use still_signal::storage_pins::{
    AccountChange, PinOutcome, SignalStorage, UsernameEntry, change_storage,
};
use still_store::account::{AccountDao, keys};
use still_store::chats::ChatDao;

use super::{Directory, note_own_write};
use crate::Result;
use crate::sender::SendQueue;
use std::sync::atomic::Ordering;

/// The name and "About" to save.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProfileSave {
    pub given_name: String,
    pub family_name: String,
    pub about: String,
}

/// How setting a username went.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UsernameOutcome {
    Set(String),
    Problem(UsernameProblem),
}

impl Directory {
    /// The account's profile as Signal has it now, and its username.
    pub async fn own_profile(
        &self,
        auth_ws: &ChatConnection,
    ) -> Result<(OwnProfile, Option<String>)> {
        let (aci, _, _, profile_key) = self.self_group_creds()?;
        let profile = fetch_own_profile(auth_ws, aci, profile_key).await?;
        let username = self
            .store
            .with_conn(|conn| AccountDao::new(conn).get_string(keys::PROFILE_USERNAME))?;
        Ok((profile, username))
    }

    /// Writes the account's name and "About", then tells the other devices.
    pub async fn save_own_profile(
        &self,
        auth_ws: &ChatConnection,
        send_queue: &SendQueue,
        next: &ProfileSave,
    ) -> Result<()> {
        let (aci, _, _, profile_key) = self.self_group_creds()?;
        // Read first: the photo, badges and the "About" emoji stay as they are.
        let mut profile = fetch_own_profile(auth_ws, aci, profile_key).await?;
        let renamed = profile.given_name != next.given_name.trim()
            || profile.family_name != next.family_name.trim();
        profile.given_name = next.given_name.trim().to_owned();
        profile.family_name = next.family_name.trim().to_owned();
        profile.about = next.about.trim().to_owned();
        write_own_profile(auth_ws, aci, profile_key, &profile).await?;

        // Still shows our own name like anyone else's.
        let full = [profile.given_name.as_str(), profile.family_name.as_str()]
            .iter()
            .filter(|s| !s.is_empty())
            .copied()
            .collect::<Vec<_>>()
            .join(" ");
        let aci_str = aci.service_id_string();
        self.store.with_conn(|conn| {
            let dao = ChatDao::new(conn);
            if let Some(me) = dao.recipient_by_aci(&aci_str)? {
                dao.set_profile(me.id, Some(&full), super::now_millis())?;
            }
            Ok(())
        })?;
        if renamed {
            let change = AccountChange {
                name: Some((profile.given_name.clone(), profile.family_name.clone())),
                ..Default::default()
            };
            if let Err(e) = self.write_account(auth_ws, send_queue, &change).await {
                // The profile is saved; the other devices still learn of it below.
                log::warn!("name not written to storage service: {e}");
            }
        }
        send_queue.announce_profile_change(auth_ws).await;
        Ok(())
    }

    /// Sets a username: `nickname` and, if given, the number after the dot.
    pub async fn set_own_username(
        &self,
        auth_ws: &ChatConnection,
        send_queue: &SendQueue,
        nickname: &str,
        number: Option<&str>,
    ) -> Result<UsernameOutcome> {
        let Some(candidates) = username_candidates(nickname, number) else {
            return Ok(UsernameOutcome::Problem(UsernameProblem::Invalid));
        };
        let set = match set_username(auth_ws, &candidates).await? {
            Ok(set) => set,
            Err(problem) => return Ok(UsernameOutcome::Problem(problem)),
        };
        self.store.with_conn(|conn| {
            AccountDao::new(conn).put_str(keys::PROFILE_USERNAME, &set.username)
        })?;
        let change = AccountChange {
            username: Some(Some(UsernameEntry {
                username: set.username.clone(),
                link_entropy: set.link_entropy,
                link_server_id: set.link_server_id,
            })),
            ..Default::default()
        };
        if let Err(e) = self.write_account(auth_ws, send_queue, &change).await {
            log::warn!("username not written to storage service: {e}");
        }
        send_queue.announce_profile_change(auth_ws).await;
        Ok(UsernameOutcome::Set(set.username))
    }

    /// Removes the account's username.
    pub async fn remove_own_username(
        &self,
        auth_ws: &ChatConnection,
        send_queue: &SendQueue,
    ) -> Result<()> {
        delete_username(auth_ws).await?;
        self.store
            .with_conn(|conn| AccountDao::new(conn).remove(keys::PROFILE_USERNAME))?;
        let change = AccountChange {
            username: Some(None),
            ..Default::default()
        };
        if let Err(e) = self.write_account(auth_ws, send_queue, &change).await {
            log::warn!("username removal not written to storage service: {e}");
        }
        send_queue.announce_profile_change(auth_ws).await;
        Ok(())
    }

    /// Notes in the account record whether there are cloud backups, for the account's other devices
    /// and for whoever restores one.
    pub async fn note_cloud_backup(
        &self,
        auth_ws: &ChatConnection,
        send_queue: &SendQueue,
        on: bool,
    ) -> Result<()> {
        let change = AccountChange {
            cloud_backup: Some(on),
            ..Default::default()
        };
        self.write_account(auth_ws, send_queue, &change).await
    }

    /// Writes a change to the account record and tells the other devices.
    async fn write_account(
        &self,
        auth_ws: &ChatConnection,
        send_queue: &SendQueue,
        change: &AccountChange,
    ) -> Result<()> {
        let (master_key, device_id) = self.store.with_conn(|conn| {
            let acct = AccountDao::new(conn);
            Ok((acct.master_key()?, acct.device_id()?))
        })?;
        let Some(master_key) = master_key else {
            return Err(SignalError::Config("no key for the storage service").into());
        };
        let storage_key = StorageKey::from_master_key(*master_key);
        let auth = fetch_storage_auth(auth_ws).await?;
        let remote = SignalStorage {
            transport: &self.transport,
            auth_header: &auth,
        };
        let outcome = change_storage(&remote, &storage_key, device_id, &[], &[], change).await?;
        if let PinOutcome::Written { previous, version } = outcome {
            log::info!("Wrote account record to storage service (v{version})");
            if !note_own_write(&self.store, previous, version)? {
                self.note_storage_changed();
                self.refresh_pending.store(true, Ordering::Release);
            }
            send_queue.announce_storage_change(auth_ws).await;
        }
        Ok(())
    }
}
