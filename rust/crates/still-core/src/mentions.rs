//! Mentions in messages sent from here. The composer writes a mention as `@` and a group
//! member's name; Signal sends it as a placeholder in the body with a range that names the
//! member's ACI, and each client shows the name it knows.

use libsignal_core::Aci;
use still_signal::proto::signalservice::{BodyRange, body_range};

/// What Signal puts in the body in place of a mention.
const PLACEHOLDER: char = '\u{FFFC}';

/// A group member as the composer names them.
#[derive(Clone, Debug)]
pub struct Mentionable {
    pub name: String,
    pub aci: Aci,
}

/// Turns each `@` followed by a member's name in `body` into a mention: the body with
/// placeholders and their ranges, counted in UTF-16 as Signal does. `None` if there is none.
///
/// An `@` counts only at the start or after a space, and the name must end there too, so an
/// address such as `ada@example.org` stays text. The longest name wins, so `@Ada Lovelace`
/// is not taken as `@Ada` followed by text.
pub fn with_mentions(body: &str, members: &[Mentionable]) -> Option<(String, Vec<BodyRange>)> {
    if !body.contains('@') {
        return None;
    }
    let mut members: Vec<&Mentionable> = members
        .iter()
        .filter(|m| !m.name.trim().is_empty())
        .collect();
    members.sort_by_key(|m| std::cmp::Reverse(m.name.len()));

    let mut out = String::with_capacity(body.len());
    let mut out_utf16 = 0u32;
    let mut ranges = Vec::new();
    let mut prev: Option<char> = None;
    let mut rest = body;
    while let Some(c) = rest.chars().next() {
        let after_at = &rest[c.len_utf8()..];
        let at_word_start = prev.is_none_or(char::is_whitespace);
        let member = (c == '@' && at_word_start)
            .then(|| {
                members.iter().find(|m| {
                    after_at.strip_prefix(m.name.as_str()).is_some_and(|tail| {
                        tail.chars()
                            .next()
                            .is_none_or(|next| !next.is_alphanumeric())
                    })
                })
            })
            .flatten();
        match member {
            Some(m) => {
                ranges.push(BodyRange {
                    start: Some(out_utf16),
                    length: Some(1),
                    associated_value: Some(body_range::AssociatedValue::MentionAci(
                        m.aci.service_id_string(),
                    )),
                });
                out.push(PLACEHOLDER);
                out_utf16 += 1;
                rest = &after_at[m.name.len()..];
                prev = m.name.chars().last();
            }
            None => {
                out.push(c);
                out_utf16 += c.len_utf16() as u32;
                rest = after_at;
                prev = Some(c);
            }
        }
    }
    (!ranges.is_empty()).then_some((out, ranges))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn member(name: &str, b: u8) -> Mentionable {
        Mentionable {
            name: name.into(),
            aci: Aci::from_uuid_bytes([b; 16]),
        }
    }

    fn mention(start: u32, b: u8) -> BodyRange {
        BodyRange {
            start: Some(start),
            length: Some(1),
            associated_value: Some(body_range::AssociatedValue::MentionAci(
                Aci::from_uuid_bytes([b; 16]).service_id_string(),
            )),
        }
    }

    #[test]
    fn a_member_after_an_at_becomes_a_mention() {
        let members = [
            member("Ada", 1),
            member("Ada Lovelace", 2),
            member("Grace", 3),
        ];
        let (body, ranges) = with_mentions("@Ada Lovelace and 😀 @Grace, @Ada.", &members).unwrap();
        assert_eq!(body, "\u{FFFC} and 😀 \u{FFFC}, \u{FFFC}.");
        // The emoji counts twice in UTF-16.
        assert_eq!(ranges, [mention(0, 2), mention(9, 3), mention(12, 1)]);
    }

    #[test]
    fn other_ats_stay_text() {
        let members = [member("Ada", 1)];
        for text in ["ada@Ada", "@Adam", "@ Ada", "@Grace", "no at"] {
            assert!(with_mentions(text, &members).is_none(), "{text}");
        }
        assert!(with_mentions("@", &[member(" ", 1)]).is_none());
    }
}
