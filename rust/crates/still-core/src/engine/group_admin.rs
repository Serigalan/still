//! The engine's side of group admins, the description, "only admins send", the group link,
//! invitations and join requests.

use std::future::Future;
use std::sync::Arc;

use libsignal_net::chat::ChatConnection;
use still_signal::groups::{JoinInfo, LinkAccess, LinkProblem, invite_link_url};
use still_store::AccountDao;
use still_store::chats::ChatDao;
use still_store::groups::{GroupDao, GroupSelf};

use super::{Member, RunningSession, StillEngine, get_or_connect_unauth};
use crate::Result;
use crate::directory::{Announce, JoinOutcome, LinkPreview};

/// Where this account stands in a group.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GroupStanding {
    Member,
    Invited,
    Requested,
    Gone,
}

/// What a group's details and its conversation show beyond its name and members.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GroupInfo {
    pub description: Option<String>,
    pub announcements_only: bool,
    pub admin: bool,
    pub standing: GroupStanding,
    /// Who invited this account, while it is invited.
    pub invited_by: Option<String>,
    /// This account may write here: a member, and an admin where only admins send.
    pub can_send: bool,
    /// This account may add members.
    pub can_add: bool,
    /// The link, while it is on.
    pub link: Option<String>,
    pub link_access: LinkAccess,
    /// Members who are admins.
    pub admins: Vec<i64>,
    /// People asking to join by link.
    pub requests: Vec<Member>,
    /// People invited who have not accepted.
    pub invited: Vec<Member>,
}

/// What opening a group link shows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GroupLinkInfo {
    Join(JoinInfo),
    Member(i64),
    Problem(LinkProblem),
    Invalid,
    /// No connection, or the server failed.
    NetworkError,
}

/// How joining went.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum JoinResult {
    Joined(i64),
    Requested(i64),
    Problem(LinkProblem),
    Invalid,
    NetworkError,
}

const ACCESS_MEMBER: i32 = 2;

impl StillEngine {
    pub fn group_info(&self, thread_id: i64) -> Result<Option<GroupInfo>> {
        let unknown = self.labels.get().unknown.clone();
        Ok(self.store.with_conn(|conn| {
            let dao = ChatDao::new(conn);
            let Some(thread) = dao.thread(thread_id)? else {
                return Ok(None);
            };
            let Some(master_key) = thread
                .group_master_key
                .as_deref()
                .and_then(|b| <[u8; 32]>::try_from(b).ok())
            else {
                return Ok(None);
            };
            let groups = GroupDao::new(conn);
            let info = groups.info(thread_id)?.unwrap_or_default();
            let name_of = |id: i64| -> still_store::Result<String> {
                Ok(dao
                    .recipient(id)?
                    .and_then(|r| r.name.or(r.profile_name).or(r.e164))
                    .unwrap_or_else(|| unknown.clone()))
            };
            let standing = match info.self_state {
                GroupSelf::Member => GroupStanding::Member,
                GroupSelf::Invited => GroupStanding::Invited,
                GroupSelf::Requested => GroupStanding::Requested,
                GroupSelf::Gone => GroupStanding::Gone,
            };
            let invited_by = match info.invited_by {
                Some(id) if standing == GroupStanding::Invited => Some(name_of(id)?),
                _ => None,
            };
            let mut requests = Vec::new();
            let mut invited = Vec::new();
            for p in groups.pending(thread_id)? {
                let m = Member {
                    id: p.recipient_id,
                    name: p.name.unwrap_or_else(|| unknown.clone()),
                };
                if p.requesting {
                    requests.push(m);
                } else {
                    invited.push(m);
                }
            }
            let link_access = LinkAccess::from_access(info.access_link);
            let link = info
                .link_password
                .as_deref()
                .filter(|p| !p.is_empty() && link_access != LinkAccess::Off)
                .map(|p| invite_link_url(master_key, p));
            let member = standing == GroupStanding::Member;
            Ok(Some(GroupInfo {
                description: info.description,
                announcements_only: info.announcements_only,
                admin: info.self_admin,
                standing,
                invited_by,
                can_send: member && (!info.announcements_only || info.self_admin),
                can_add: member && (info.self_admin || info.access_members == ACCESS_MEMBER),
                link,
                link_access,
                admins: groups.admins(thread_id)?,
                requests,
                invited,
            }))
        })?)
    }

    /// Runs a group change in the background and tells the group's members about it.
    fn group_change<F, Fut>(&self, thread_id: i64, change: F)
    where
        F: FnOnce(Arc<RunningSession>, Arc<ChatConnection>) -> Fut + Send + 'static,
        Fut: Future<Output = Result<Announce>> + Send,
    {
        let Some(sess) = self.running_session() else {
            return;
        };
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        self.runtime.spawn(async move {
            let Some(auth_ws) = sess.receive_loop.active_connection().await else {
                return;
            };
            match change(Arc::clone(&sess), Arc::clone(&auth_ws)).await {
                Ok((signed, former)) => {
                    if !signed.is_empty() {
                        let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                        sess.send_queue
                            .announce_group_change(
                                &auth_ws,
                                unauth.as_deref(),
                                thread_id,
                                Some(signed),
                                &former,
                            )
                            .await;
                    }
                }
                Err(e) => log::warn!("group change failed: {e}"),
            }
            events.on_data_changed();
        });
    }

    pub fn set_member_admin(&self, thread_id: i64, member_id: i64, admin: bool) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .set_member_admin(&ws, thread_id, member_id, admin)
                .await
        });
    }

    pub fn set_group_description(&self, thread_id: i64, text: &str) {
        let text = text.to_owned();
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .change_group_description(&ws, thread_id, &text)
                .await
        });
    }

    pub fn set_announcements_only(&self, thread_id: i64, on: bool) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .set_announcements_only(&ws, thread_id, on)
                .await
        });
    }

    pub fn set_group_link(&self, thread_id: i64, access: LinkAccess, reset: bool) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .set_group_link(&ws, thread_id, access, reset)
                .await
        });
    }

    pub fn answer_join_request(&self, thread_id: i64, member_id: i64, approve: bool) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .answer_join_request(&ws, thread_id, member_id, approve)
                .await
        });
    }

    pub fn revoke_group_invite(&self, thread_id: i64, member_id: i64) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .revoke_invite(&ws, thread_id, member_id)
                .await
        });
    }

    pub fn accept_group_invite(&self, thread_id: i64) {
        let store = self.store.clone();
        self.group_change(thread_id, move |sess, ws| async move {
            let res = sess.directory.accept_invite(&ws, thread_id).await;
            if res.is_ok() {
                // Accepting a group is accepting its people's messages.
                let _ = store.with_conn(|conn| ChatDao::new(conn).drop_request(thread_id));
            }
            res
        });
    }

    pub fn decline_group_invite(&self, thread_id: i64) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory.decline_invite(&ws, thread_id).await
        });
    }

    pub fn cancel_join_request(&self, thread_id: i64) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .cancel_join_request(&ws, thread_id)
                .await
                .map(|()| (Vec::new(), Vec::new()))
        });
    }

    /// Reads a group again, as when its details open, so new join requests show.
    pub fn refresh_group(&self, thread_id: i64) {
        self.group_change(thread_id, move |sess, ws| async move {
            sess.directory
                .refresh_group(&ws, thread_id)
                .await
                .map(|()| (Vec::new(), Vec::new()))
        });
    }

    /// What a group link leads to. Waits for the server.
    pub fn group_link_info(&self, url: &str) -> GroupLinkInfo {
        let Some(sess) = self.running_session() else {
            return GroupLinkInfo::NetworkError;
        };
        let url = url.to_owned();
        self.runtime.block_on(async move {
            let Some(ws) = sess.receive_loop.active_connection().await else {
                return GroupLinkInfo::NetworkError;
            };
            match sess.directory.preview_group_link(&ws, &url).await {
                Ok(LinkPreview::Join(info)) => GroupLinkInfo::Join(info),
                Ok(LinkPreview::Member(tid)) => GroupLinkInfo::Member(tid),
                Ok(LinkPreview::Problem(p)) => GroupLinkInfo::Problem(p),
                Ok(LinkPreview::Invalid) => GroupLinkInfo::Invalid,
                Err(e) => {
                    log::warn!("group link failed: {e}");
                    GroupLinkInfo::NetworkError
                }
            }
        })
    }

    /// Joins by link, or asks to. Waits for the server.
    pub fn join_group(&self, url: &str) -> JoinResult {
        let Some(sess) = self.running_session() else {
            return JoinResult::NetworkError;
        };
        let url = url.to_owned();
        let transport = Arc::clone(&self.transport);
        let events = Arc::clone(&self.events);
        let result = self.runtime.block_on(async move {
            let Some(ws) = sess.receive_loop.active_connection().await else {
                return JoinResult::NetworkError;
            };
            match sess.directory.join_group_by_link(&ws, &url).await {
                Ok(JoinOutcome::Joined(tid, (signed, former))) => {
                    if !signed.is_empty() {
                        let unauth = get_or_connect_unauth(&transport, &sess.unauth_ws).await;
                        sess.send_queue
                            .announce_group_change(
                                &ws,
                                unauth.as_deref(),
                                tid,
                                Some(signed),
                                &former,
                            )
                            .await;
                    }
                    JoinResult::Joined(tid)
                }
                Ok(JoinOutcome::Requested(tid)) => JoinResult::Requested(tid),
                Ok(JoinOutcome::Problem(p)) => JoinResult::Problem(p),
                Ok(JoinOutcome::Invalid) => JoinResult::Invalid,
                Err(e) => {
                    log::warn!("joining failed: {e}");
                    JoinResult::NetworkError
                }
            }
        });
        events.on_data_changed();
        result
    }

    /// This account's recipient id, so a member list can leave it out of what it offers.
    pub fn own_recipient(&self) -> Result<Option<i64>> {
        Ok(self.store.with_conn(|conn| {
            let Some(aci) = AccountDao::new(conn).aci()? else {
                return Ok(None);
            };
            Ok(ChatDao::new(conn).recipient_by_aci(&aci)?.map(|r| r.id))
        })?)
    }
}
