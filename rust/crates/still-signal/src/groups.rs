//! Group invite links, roles, descriptions, "only admins send", invitations and join requests,
//! as Signal's Groups v2 has them.

use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::{URL_SAFE, URL_SAFE_NO_PAD};
use bytes::Bytes;
use http::{HeaderMap, HeaderValue, Method, StatusCode};
use libsignal_core::{Aci, ServiceId};
use prost::Message as _;
use zkgroup::groups::{GroupMasterKey, GroupSecretParams};

use crate::directory::{
    GroupCandidate, build_member_proto, decrypt_group_attribute_blob, encrypt_group_attribute,
    random_32,
};
use crate::env::STORAGE_HTTP_HOST;
use crate::proto::groups as gp;
use crate::transport::SignalTransport;
use crate::{Result, SignalError};

use gp::access_control::AccessRequired;
use gp::group_change::{Actions, actions as act};

/// Who may join a group by its link.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LinkAccess {
    Off,
    /// Anyone with the link joins at once.
    Anyone,
    /// Anyone with the link asks, and an admin approves.
    Approval,
}

impl LinkAccess {
    pub fn from_access(access: i32) -> Self {
        match AccessRequired::try_from(access) {
            Ok(AccessRequired::Any) => Self::Anyone,
            Ok(AccessRequired::Administrator) => Self::Approval,
            _ => Self::Off,
        }
    }

    fn access(self) -> AccessRequired {
        match self {
            Self::Off => AccessRequired::Unsatisfiable,
            Self::Anyone => AccessRequired::Any,
            Self::Approval => AccessRequired::Administrator,
        }
    }
}

const LINK_PREFIX: &str = "https://signal.group/#";

/// The link that lets people join the group, as Signal writes it.
pub fn invite_link_url(master_key: [u8; 32], password: &[u8]) -> String {
    let link = gp::GroupInviteLink {
        contents: Some(gp::group_invite_link::Contents::ContentsV1(
            gp::group_invite_link::GroupInviteLinkContentsV1 {
                group_master_key: master_key.to_vec(),
                invite_link_password: password.to_vec(),
            },
        )),
    };
    format!(
        "{LINK_PREFIX}{}",
        URL_SAFE_NO_PAD.encode(link.encode_to_vec())
    )
}

/// The group master key and link password in a group link, if `url` is one.
pub fn parse_invite_link(url: &str) -> Option<([u8; 32], Vec<u8>)> {
    let url = url.trim();
    let rest = [
        "https://signal.group/#",
        "sgnl://signal.group/#",
        "signal.group/#",
    ]
    .iter()
    .find_map(|p| url.strip_prefix(p))?;
    let rest = rest.trim_end_matches('=');
    let bytes = URL_SAFE_NO_PAD
        .decode(rest)
        .or_else(|_| URL_SAFE.decode(rest))
        .ok()?;
    let link = gp::GroupInviteLink::decode(bytes.as_slice()).ok()?;
    let gp::group_invite_link::Contents::ContentsV1(v1) = link.contents?;
    let key = <[u8; 32]>::try_from(v1.group_master_key.as_slice()).ok()?;
    (!v1.invite_link_password.is_empty()).then_some((key, v1.invite_link_password))
}

/// A new random link password, as Signal makes them.
pub fn new_link_password() -> Vec<u8> {
    random_32()[..16].to_vec()
}

fn user_id(params: &GroupSecretParams, who: ServiceId) -> Vec<u8> {
    zkgroup::serialize(&params.encrypt_service_id(who)).to_vec()
}

/// Makes a member an admin or takes it away.
pub fn build_member_role_actions(
    params: &GroupSecretParams,
    version: u32,
    aci: Aci,
    admin: bool,
) -> Actions {
    let role = if admin {
        gp::member::Role::Administrator
    } else {
        gp::member::Role::Default
    };
    Actions {
        version,
        modify_member_roles: vec![act::ModifyMemberRoleAction {
            user_id: user_id(params, aci.into()),
            role: role as i32,
        }],
        ..Default::default()
    }
}

/// Sets the group's description; an empty one removes it. Like Signal's apps, an empty text is
/// still sent encrypted, so every client reads it the same way.
pub fn build_description_actions(params: &GroupSecretParams, version: u32, text: &str) -> Actions {
    let blob = gp::GroupAttributeBlob {
        content: Some(gp::group_attribute_blob::Content::DescriptionText(
            text.trim().to_owned(),
        )),
    };
    Actions {
        version,
        modify_description: Some(act::ModifyDescriptionAction {
            description: encrypt_group_attribute(params, &blob),
        }),
        ..Default::default()
    }
}

/// Lets only admins send messages, or everyone again.
pub fn build_announcements_only_actions(version: u32, on: bool) -> Actions {
    Actions {
        version,
        modify_announcements_only: Some(act::ModifyAnnouncementsOnlyAction {
            announcements_only: on,
        }),
        ..Default::default()
    }
}

/// Turns the group link on, off or to approval. A `new_password` makes the old link stop working;
/// a group without a password needs one before its link can be turned on.
pub fn build_invite_link_actions(
    version: u32,
    access: LinkAccess,
    new_password: Option<Vec<u8>>,
) -> Actions {
    Actions {
        version,
        modify_add_from_invite_link_access: Some(act::ModifyAddFromInviteLinkAccessControlAction {
            add_from_invite_link_access: access.access() as i32,
        }),
        modify_invite_link_password: new_password.map(|p| act::ModifyInviteLinkPasswordAction {
            invite_link_password: p,
        }),
        ..Default::default()
    }
}

/// Lets in, or turns away, someone who asked to join by link.
pub fn build_answer_request_actions(
    params: &GroupSecretParams,
    version: u32,
    aci: Aci,
    approve: bool,
) -> Actions {
    let id = user_id(params, aci.into());
    if approve {
        Actions {
            version,
            promote_members_pending_admin_approval: vec![
                act::PromoteMemberPendingAdminApprovalAction {
                    user_id: id,
                    role: gp::member::Role::Default as i32,
                },
            ],
            ..Default::default()
        }
    } else {
        Actions {
            version,
            delete_members_pending_admin_approval: vec![
                act::DeleteMemberPendingAdminApprovalAction {
                    deleted_user_id: id,
                },
            ],
            ..Default::default()
        }
    }
}

/// Withdraws an invitation, someone else's or, to decline it, this account's own.
pub fn build_revoke_invite_actions(
    params: &GroupSecretParams,
    version: u32,
    invitee: ServiceId,
) -> Actions {
    Actions {
        version,
        delete_members_pending_profile_key: vec![act::DeleteMemberPendingProfileKeyAction {
            deleted_user_id: user_id(params, invitee),
        }],
        ..Default::default()
    }
}

/// Accepts an invitation, which gives the group this account's profile key. `by_number` when
/// the invitation went to the account's phone number identity (PNI).
pub fn build_accept_invite_actions(
    params: &GroupSecretParams,
    version: u32,
    me: &GroupCandidate,
    pni: Option<libsignal_core::Pni>,
) -> Result<Actions> {
    let presentation = build_member_proto(params, me, gp::member::Role::Default)?.presentation;
    Ok(match pni {
        Some(_) => Actions {
            version,
            promote_members_pending_pni_aci_profile_key: vec![
                act::PromoteMemberPendingPniAciProfileKeyAction {
                    presentation,
                    ..Default::default()
                },
            ],
            ..Default::default()
        },
        None => Actions {
            version,
            promote_members_pending_profile_key: vec![act::PromoteMemberPendingProfileKeyAction {
                presentation,
                ..Default::default()
            }],
            ..Default::default()
        },
    })
}

/// Joins by link, at once or, where an admin must approve, as a request.
pub fn build_join_actions(
    params: &GroupSecretParams,
    version: u32,
    me: &GroupCandidate,
    approval: bool,
) -> Result<Actions> {
    let member = build_member_proto(params, me, gp::member::Role::Default)?;
    Ok(if approval {
        Actions {
            version,
            add_members_pending_admin_approval: vec![act::AddMemberPendingAdminApprovalAction {
                // The server sets the time.
                added: Some(gp::MemberPendingAdminApproval {
                    presentation: member.presentation,
                    ..Default::default()
                }),
            }],
            ..Default::default()
        }
    } else {
        Actions {
            version,
            add_members: vec![act::AddMemberAction {
                added: Some(member),
                join_from_invite_link: true,
            }],
            ..Default::default()
        }
    })
}

/// Withdraws this account's request to join.
pub fn build_cancel_request_actions(params: &GroupSecretParams, version: u32, me: Aci) -> Actions {
    build_answer_request_actions(params, version, me, false)
}

/// What a group link shows before joining.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct JoinInfo {
    pub title: String,
    pub description: Option<String>,
    pub member_count: u32,
    /// An admin has to approve whoever joins.
    pub approval: bool,
    pub revision: u32,
    /// This account already asked and waits.
    pub requested: bool,
}

/// Why a group link cannot be used.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LinkProblem {
    /// Turned off or reset.
    NotActive,
    /// An admin removed this account; it cannot come back by link.
    Banned,
    /// No such group.
    Gone,
}

/// Reads what a group link leads to (`GET /v1/groups/join/`), or why it does not work.
pub async fn fetch_join_info(
    transport: &SignalTransport,
    auth_header: &str,
    master_key: [u8; 32],
    password: &[u8],
) -> Result<std::result::Result<JoinInfo, LinkProblem>> {
    let params = GroupSecretParams::derive_from_master_key(GroupMasterKey::new(master_key));
    let mut headers = HeaderMap::new();
    headers.insert(
        http::header::AUTHORIZATION,
        HeaderValue::from_str(auth_header).map_err(|_| SignalError::Config("invalid auth"))?,
    );
    let path = format!("/v1/groups/join/{}", URL_SAFE_NO_PAD.encode(password));
    let reply = transport
        .https_request(
            STORAGE_HTTP_HOST,
            Method::GET,
            &path,
            headers,
            None,
            Duration::from_secs(30),
        )
        .await?;
    if reply.status == StatusCode::FORBIDDEN {
        let banned = reply
            .headers
            .get("x-signal-forbidden-reason")
            .and_then(|v| v.to_str().ok())
            .is_some_and(|v| v.eq_ignore_ascii_case("banned"));
        return Ok(Err(if banned {
            LinkProblem::Banned
        } else {
            LinkProblem::NotActive
        }));
    }
    if reply.status == StatusCode::NOT_FOUND {
        return Ok(Err(LinkProblem::Gone));
    }
    let reply = reply.ensure_success("/v1/groups/join/")?;
    let info = gp::GroupJoinInfo::decode(reply.body)?;
    let title = match decrypt_group_attribute_blob(&params, &info.title) {
        Some(gp::GroupAttributeBlob {
            content: Some(gp::group_attribute_blob::Content::Title(t)),
        }) => t,
        _ => String::new(),
    };
    let description = match decrypt_group_attribute_blob(&params, &info.description) {
        Some(gp::GroupAttributeBlob {
            content: Some(gp::group_attribute_blob::Content::DescriptionText(d)),
        }) if !d.trim().is_empty() => Some(d),
        _ => None,
    };
    let approval = AccessRequired::try_from(info.add_from_invite_link)
        .is_ok_and(|a| a == AccessRequired::Administrator);
    if !approval
        && AccessRequired::try_from(info.add_from_invite_link)
            .is_ok_and(|a| a != AccessRequired::Any)
    {
        return Ok(Err(LinkProblem::NotActive));
    }
    Ok(Ok(JoinInfo {
        title,
        description,
        member_count: info.member_count,
        approval,
        revision: info.version,
        requested: info.pending_admin_approval,
    }))
}

/// Applies a change that only the link allows, such as joining (`PATCH /v2/groups/` with the
/// link's password), and returns the server-signed change to announce.
pub async fn patch_group_by_link(
    transport: &SignalTransport,
    auth_header: &str,
    actions: &Actions,
    password: &[u8],
) -> Result<gp::GroupChange> {
    let mut headers = HeaderMap::new();
    headers.insert(
        http::header::AUTHORIZATION,
        HeaderValue::from_str(auth_header).map_err(|_| SignalError::Config("invalid auth"))?,
    );
    headers.insert(
        http::header::CONTENT_TYPE,
        HeaderValue::from_static("application/x-protobuf"),
    );
    let path = format!(
        "/v2/groups/?inviteLinkPassword={}",
        URL_SAFE_NO_PAD.encode(password)
    );
    let reply = transport
        .https_request(
            STORAGE_HTTP_HOST,
            Method::PATCH,
            &path,
            headers,
            Some(Bytes::from(actions.encode_to_vec())),
            Duration::from_secs(30),
        )
        .await?
        .ensure_success("PATCH /v2/groups/ by link")?;
    let resp = gp::GroupChangeResponse::decode(reply.body)?;
    resp.group_change.ok_or(SignalError::InvalidEnvelope(
        "missing group_change in PATCH response",
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn group_links_read_back_what_they_were_made_of() {
        let key = [7u8; 32];
        let password = new_link_password();
        assert_eq!(password.len(), 16);
        let url = invite_link_url(key, &password);
        assert!(url.starts_with("https://signal.group/#"));
        assert_eq!(parse_invite_link(&url), Some((key, password.clone())));
        // Pasted with a space, or with padding, it is still the same link.
        assert_eq!(
            parse_invite_link(&format!(" {url}== ")),
            Some((key, password))
        );
        assert_eq!(parse_invite_link("https://signal.group/#notalink"), None);
        assert_eq!(parse_invite_link("https://example.org/#abc"), None);
    }

    #[test]
    fn a_description_reads_back_and_an_empty_one_is_still_encrypted() {
        let params = GroupSecretParams::derive_from_master_key(GroupMasterKey::new([3; 32]));
        let read = |text: &str| {
            let actions = build_description_actions(&params, 5, text);
            assert_eq!(actions.version, 5);
            let bytes = actions.modify_description.unwrap().description;
            assert!(!bytes.is_empty());
            match decrypt_group_attribute_blob(&params, &bytes)
                .unwrap()
                .content
            {
                Some(gp::group_attribute_blob::Content::DescriptionText(d)) => d,
                other => panic!("not a description: {other:?}"),
            }
        };
        assert_eq!(read("  Proben dienstags \n"), "Proben dienstags");
        assert_eq!(read(""), "");
    }

    #[test]
    fn link_access_reads_signals_values() {
        assert_eq!(
            LinkAccess::from_access(AccessRequired::Any as i32),
            LinkAccess::Anyone
        );
        assert_eq!(
            LinkAccess::from_access(AccessRequired::Administrator as i32),
            LinkAccess::Approval
        );
        assert_eq!(
            LinkAccess::from_access(AccessRequired::Unsatisfiable as i32),
            LinkAccess::Off
        );
        assert_eq!(LinkAccess::from_access(0), LinkAccess::Off);
    }
}
