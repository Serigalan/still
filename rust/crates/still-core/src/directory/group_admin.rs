//! Group admins, description, "only admins send", the group link, invitations and join requests.

use libsignal_core::{Aci, ServiceId};
use libsignal_net::chat::ChatConnection;
use prost::Message as _;
use still_signal::SignalError;
use still_signal::cipher::{parse_aci, parse_pni};
use still_signal::directory::{
    GroupCandidate, fetch_group_state, fetch_profile_credential, group_id_b64_from_master_key,
};
use still_signal::groups::{
    JoinInfo, LinkAccess, LinkProblem, build_accept_invite_actions,
    build_announcements_only_actions, build_answer_request_actions, build_cancel_request_actions,
    build_description_actions, build_invite_link_actions, build_join_actions,
    build_member_role_actions, build_revoke_invite_actions, fetch_join_info, new_link_password,
    parse_invite_link, patch_group_by_link,
};
use still_store::chats::{ChatDao, ThreadRow};
use still_store::groups::{GroupDao, GroupSelf};
use zkgroup::groups::{GroupMasterKey, GroupSecretParams};

use super::Directory;
use crate::Result;

/// A signed group change to announce, and who was in the group before it.
pub type Announce = (Vec<u8>, Vec<String>);

/// What a group link leads to.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum LinkPreview {
    Join(JoinInfo),
    /// This account is in the group already.
    Member(i64),
    Problem(LinkProblem),
    /// Not a group link.
    Invalid,
}

/// How joining by link went.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum JoinOutcome {
    /// In the group, with this conversation.
    Joined(i64, Announce),
    /// Asked; an admin has to approve. The conversation waits.
    Requested(i64),
    Problem(LinkProblem),
    Invalid,
}

impl Directory {
    fn member_service_id(&self, member_id: i64) -> Result<ServiceId> {
        let r = self
            .store
            .with_conn(|conn| ChatDao::new(conn).recipient(member_id))?
            .ok_or(SignalError::Config("no such member"))?;
        if let Some(aci) = parse_aci(r.aci.as_deref(), None) {
            return Ok(aci.into());
        }
        parse_pni(r.pni.as_deref(), None)
            .map(Into::into)
            .ok_or_else(|| SignalError::Config("member has no service id").into())
    }

    fn member_aci(&self, member_id: i64) -> Result<Aci> {
        match self.member_service_id(member_id)? {
            ServiceId::Aci(aci) => Ok(aci),
            ServiceId::Pni(_) => Err(SignalError::Config("member has no ACI").into()),
        }
    }

    /// Makes a member an admin, or takes it away.
    pub async fn set_member_admin(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
        member_id: i64,
        admin: bool,
    ) -> Result<Announce> {
        let aci = self.member_aci(member_id)?;
        self.patch_group_with(auth_ws, thread_id, move |params, version, _| {
            Ok(build_member_role_actions(params, version, aci, admin))
        })
        .await
    }

    /// Sets or, when empty, removes the group description.
    pub async fn change_group_description(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
        text: &str,
    ) -> Result<Announce> {
        let text = text.to_owned();
        self.patch_group_with(auth_ws, thread_id, move |params, version, _| {
            Ok(build_description_actions(params, version, &text))
        })
        .await
    }

    /// Lets only admins send, or everyone again.
    pub async fn set_announcements_only(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
        on: bool,
    ) -> Result<Announce> {
        self.patch_group_with(auth_ws, thread_id, move |_, version, _| {
            Ok(build_announcements_only_actions(version, on))
        })
        .await
    }

    /// Turns the group link on, off or to approval; `reset` makes the old link stop working.
    pub async fn set_group_link(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
        access: LinkAccess,
        reset: bool,
    ) -> Result<Announce> {
        let has_password = self
            .store
            .with_conn(|conn| GroupDao::new(conn).info(thread_id))?
            .and_then(|i| i.link_password)
            .is_some_and(|p| !p.is_empty());
        let password =
            (reset || (access != LinkAccess::Off && !has_password)).then(new_link_password);
        self.patch_group_with(auth_ws, thread_id, move |_, version, _| {
            Ok(build_invite_link_actions(version, access, password))
        })
        .await
    }

    /// Lets in, or turns away, someone who asked to join by link.
    pub async fn answer_join_request(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
        member_id: i64,
        approve: bool,
    ) -> Result<Announce> {
        let aci = self.member_aci(member_id)?;
        self.patch_group_with(auth_ws, thread_id, move |params, version, _| {
            Ok(build_answer_request_actions(params, version, aci, approve))
        })
        .await
    }

    /// Withdraws someone's invitation.
    pub async fn revoke_invite(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
        member_id: i64,
    ) -> Result<Announce> {
        let sid = self.member_service_id(member_id)?;
        self.patch_group_with(auth_ws, thread_id, move |params, version, _| {
            Ok(build_revoke_invite_actions(params, version, sid))
        })
        .await
    }

    /// Which of this account's identities the group invited: `Some(pni)` for its phone number.
    async fn own_invitation(
        &self,
        auth_ws: &ChatConnection,
        thread: &ThreadRow,
    ) -> Result<Option<libsignal_core::Pni>> {
        let (self_aci, self_pni, auth_salt, _) = self.self_group_creds()?;
        let master_key = master_key_of(thread)?;
        let params = GroupSecretParams::derive_from_master_key(GroupMasterKey::new(master_key));
        let auth = self
            .group_authorization(
                auth_ws,
                self_aci,
                self_pni,
                auth_salt.as_deref().map(Vec::as_slice),
                &params,
            )
            .await?;
        let state = fetch_group_state(&self.transport, master_key, &auth).await?;
        let by_number = state
            .invited
            .iter()
            .any(|i| matches!(i.invitee, ServiceId::Pni(p) if Some(p) == self_pni));
        let by_aci = state
            .invited
            .iter()
            .any(|i| i.invitee == ServiceId::from(self_aci));
        match (by_aci, by_number) {
            (true, _) => Ok(None),
            (false, true) => Ok(self_pni),
            (false, false) => Err(SignalError::Config("not invited").into()),
        }
    }

    /// Accepts this account's invitation into the group.
    pub async fn accept_invite(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
    ) -> Result<Announce> {
        let thread = self.thread_row(thread_id)?;
        let pni = self.own_invitation(auth_ws, &thread).await?;
        let (self_aci, _, _, own_pk) = self.self_group_creds()?;
        let credential = fetch_profile_credential(auth_ws, self_aci, own_pk).await?;
        let me = GroupCandidate {
            aci: self_aci,
            credential: Some(credential),
        };
        self.patch_group_with(auth_ws, thread_id, move |params, version, _| {
            build_accept_invite_actions(params, version, &me, pni)
        })
        .await
    }

    /// Declines this account's invitation.
    pub async fn decline_invite(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
    ) -> Result<Announce> {
        let thread = self.thread_row(thread_id)?;
        let pni = self.own_invitation(auth_ws, &thread).await?;
        let res = self
            .patch_group_with(auth_ws, thread_id, move |params, version, self_aci| {
                let me: ServiceId = match pni {
                    Some(p) => p.into(),
                    None => self_aci.into(),
                };
                Ok(build_revoke_invite_actions(params, version, me))
            })
            .await?;
        self.store
            .with_conn(|conn| GroupDao::new(conn).set_self_state(thread_id, GroupSelf::Gone))?;
        Ok(res)
    }

    fn thread_row(&self, thread_id: i64) -> Result<ThreadRow> {
        self.store
            .with_conn(|conn| ChatDao::new(conn).thread(thread_id))?
            .ok_or_else(|| SignalError::Config("group thread missing").into())
    }

    async fn link_auth(
        &self,
        auth_ws: &ChatConnection,
        master_key: [u8; 32],
    ) -> Result<(GroupSecretParams, zeroize::Zeroizing<String>)> {
        let (self_aci, self_pni, auth_salt, _) = self.self_group_creds()?;
        let params = GroupSecretParams::derive_from_master_key(GroupMasterKey::new(master_key));
        let auth = self
            .group_authorization(
                auth_ws,
                self_aci,
                self_pni,
                auth_salt.as_deref().map(Vec::as_slice),
                &params,
            )
            .await?;
        Ok((params, auth))
    }

    fn member_thread_for(&self, master_key: [u8; 32]) -> Result<Option<i64>> {
        let group_id = group_id_b64_from_master_key(master_key);
        Ok(self.store.with_conn(|conn| {
            let Some(t) = ChatDao::new(conn).thread_by_group(&group_id)? else {
                return Ok(None);
            };
            let state = GroupDao::new(conn).info(t.id)?.map(|i| i.self_state);
            let member = !ChatDao::new(conn).group_members(t.id)?.is_empty()
                && matches!(state, None | Some(GroupSelf::Member));
            Ok(member.then_some(t.id))
        })?)
    }

    /// What a group link leads to, before joining.
    pub async fn preview_group_link(
        &self,
        auth_ws: &ChatConnection,
        url: &str,
    ) -> Result<LinkPreview> {
        let Some((master_key, password)) = parse_invite_link(url) else {
            return Ok(LinkPreview::Invalid);
        };
        if let Some(tid) = self.member_thread_for(master_key)? {
            return Ok(LinkPreview::Member(tid));
        }
        let (_, auth) = self.link_auth(auth_ws, master_key).await?;
        Ok(
            match fetch_join_info(&self.transport, &auth, master_key, &password).await? {
                Ok(info) => LinkPreview::Join(info),
                Err(problem) => LinkPreview::Problem(problem),
            },
        )
    }

    /// Joins a group by its link or, where an admin must approve, asks to.
    pub async fn join_group_by_link(
        &self,
        auth_ws: &ChatConnection,
        url: &str,
    ) -> Result<JoinOutcome> {
        let Some((master_key, password)) = parse_invite_link(url) else {
            return Ok(JoinOutcome::Invalid);
        };
        if let Some(tid) = self.member_thread_for(master_key)? {
            return Ok(JoinOutcome::Joined(tid, (Vec::new(), Vec::new())));
        }
        let (params, auth) = self.link_auth(auth_ws, master_key).await?;
        let info = match fetch_join_info(&self.transport, &auth, master_key, &password).await? {
            Ok(info) => info,
            Err(problem) => return Ok(JoinOutcome::Problem(problem)),
        };
        let (self_aci, self_pni, auth_salt, own_pk) = self.self_group_creds()?;
        let credential = fetch_profile_credential(auth_ws, self_aci, own_pk).await?;
        let me = GroupCandidate {
            aci: self_aci,
            credential: Some(credential),
        };
        let thread_id = self.group_thread_for(master_key, &info.title)?;
        if !info.requested {
            let actions =
                build_join_actions(&params, info.revision.saturating_add(1), &me, info.approval)?;
            let signed = patch_group_by_link(&self.transport, &auth, &actions, &password).await?;
            if !info.approval {
                let thread = self.thread_row(thread_id)?;
                self.fetch_group(
                    auth_ws,
                    &thread,
                    self_aci,
                    self_pni,
                    auth_salt.as_deref().map(Vec::as_slice),
                )
                .await?;
                return Ok(JoinOutcome::Joined(
                    thread_id,
                    (signed.encode_to_vec(), Vec::new()),
                ));
            }
        }
        self.store.transaction(|conn| {
            let groups = GroupDao::new(conn);
            let mut gi = groups.info(thread_id)?.unwrap_or_default();
            gi.self_state = GroupSelf::Requested;
            gi.description = info.description.clone();
            gi.link_password = Some(password.clone());
            groups.put_info(thread_id, &gi)?;
            let dao = ChatDao::new(conn);
            if let Some(t) = dao.thread(thread_id)? {
                dao.set_group(thread_id, t.title.as_deref(), 0, t.expire_timer, false)?;
            }
            Ok(())
        })?;
        Ok(JoinOutcome::Requested(thread_id))
    }

    /// Withdraws this account's request to join.
    pub async fn cancel_join_request(
        &self,
        auth_ws: &ChatConnection,
        thread_id: i64,
    ) -> Result<()> {
        let thread = self.thread_row(thread_id)?;
        let master_key = master_key_of(&thread)?;
        let password = self
            .store
            .with_conn(|conn| GroupDao::new(conn).info(thread_id))?
            .and_then(|i| i.link_password)
            .ok_or(SignalError::Config("no link for this group"))?;
        let (params, auth) = self.link_auth(auth_ws, master_key).await?;
        let (self_aci, _, _, _) = self.self_group_creds()?;
        let revision = match fetch_join_info(&self.transport, &auth, master_key, &password).await? {
            Ok(info) if info.requested => info.revision,
            // Answered or gone already: nothing left to withdraw.
            _ => {
                self.store.with_conn(|conn| {
                    GroupDao::new(conn).set_self_state(thread_id, GroupSelf::Gone)
                })?;
                return Ok(());
            }
        };
        let actions = build_cancel_request_actions(&params, revision.saturating_add(1), self_aci);
        patch_group_by_link(&self.transport, &auth, &actions, &password).await?;
        self.store
            .with_conn(|conn| GroupDao::new(conn).set_self_state(thread_id, GroupSelf::Gone))?;
        Ok(())
    }

    /// The conversation for a group, made with the title from its link if there is none yet.
    fn group_thread_for(&self, master_key: [u8; 32], title: &str) -> Result<i64> {
        let group_id = group_id_b64_from_master_key(master_key);
        Ok(self.store.with_conn(|conn| {
            let dao = ChatDao::new(conn);
            if let Some(t) = dao.thread_by_group(&group_id)? {
                return Ok(t.id);
            }
            dao.insert_thread(&ThreadRow {
                id: 0,
                recipient_id: None,
                group_id: Some(group_id),
                group_master_key: Some(master_key.to_vec()),
                title: (!title.trim().is_empty()).then(|| title.to_owned()),
                last_message_at: super::now_millis(),
                snippet: None,
                unread: 0,
                expire_timer: 0,
                group_revision: -1,
                can_edit: false,
                muted: false,
                pinned: false,
                blocked: false,
                archived: false,
            })
        })?)
    }

    /// Reads a group again now, as when its details are opened: requests to join and other
    /// changes reach Still only this way or with the next message.
    pub async fn refresh_group(&self, auth_ws: &ChatConnection, thread_id: i64) -> Result<()> {
        let thread = self.thread_row(thread_id)?;
        if thread.group_master_key.is_none() {
            return Ok(());
        }
        let current = self
            .store
            .with_conn(|conn| GroupDao::new(conn).info(thread_id))?
            .map(|i| i.self_state);
        if matches!(current, Some(GroupSelf::Requested | GroupSelf::Gone)) {
            return Ok(());
        }
        let (self_aci, self_pni, auth_salt, _) = self.self_group_creds()?;
        self.fetch_group(
            auth_ws,
            &thread,
            self_aci,
            self_pni,
            auth_salt.as_deref().map(Vec::as_slice),
        )
        .await
    }
}

fn master_key_of(thread: &ThreadRow) -> Result<[u8; 32]> {
    thread
        .group_master_key
        .as_deref()
        .and_then(|b| <[u8; 32]>::try_from(b).ok())
        .ok_or_else(|| SignalError::Config("group missing master key").into())
}
