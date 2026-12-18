//! Phone numbers as people type them, turned into the international form Signal uses.

/// Country calling codes of one or two digits. No longer code begins with one of these, so a
/// number's code is the one of these it starts with, or else its first three digits.
const SHORT_CODES: &[&str] = &[
    "1", "7", "20", "27", "30", "31", "32", "33", "34", "36", "39", "40", "41", "43", "44", "45",
    "46", "47", "48", "49", "51", "52", "53", "54", "55", "56", "57", "58", "60", "61", "62", "63",
    "64", "65", "66", "81", "82", "84", "86", "90", "91", "92", "93", "94", "95", "98",
];

/// The country calling code of an international number such as "+4915112345678".
pub fn country_code(e164: &str) -> Option<&str> {
    let digits = e164.strip_prefix('+')?;
    if let Some(short) = SHORT_CODES.iter().find(|c| digits.starts_with(**c)) {
        return Some(&digits[..short.len()]);
    }
    digits.get(..3)
}

/// A number as typed, such as "0151 2345678", "+49 (151) 234-5678" or "0049151…", in the form
/// "+49151…". A number without a country code takes the one of [`own`], this account's number.
/// None if it cannot be a phone number.
pub fn normalize(input: &str, own: Option<&str>) -> Option<String> {
    let trimmed = input.trim();
    if trimmed.is_empty()
        || !trimmed
            .chars()
            .all(|c| c.is_ascii_digit() || " +-/().".contains(c))
    {
        return None;
    }
    let digits: String = trimmed.chars().filter(char::is_ascii_digit).collect();
    let international = if trimmed.starts_with('+') {
        digits
    } else if let Some(rest) = digits.strip_prefix("00") {
        rest.to_owned()
    } else if let Some(national) = digits.strip_prefix('0') {
        format!("{}{}", country_code(own?)?, national)
    } else {
        // Neither "+", "00" nor a leading 0: taken as already carrying its country code.
        digits
    };
    // E.164 allows at most 15 digits; shorter than 7 is no one's phone.
    (7..=15)
        .contains(&international.len())
        .then(|| format!("+{international}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_are_written_as_signal_knows_them() {
        let own = Some("+4915112345678");
        assert_eq!(country_code("+4915112345678"), Some("49"));
        assert_eq!(country_code("+15551234567"), Some("1"));
        assert_eq!(country_code("+353861234567"), Some("353"));
        assert_eq!(
            normalize("0151 2345678", own).as_deref(),
            Some("+491512345678")
        );
        assert_eq!(
            normalize("+49 (151) 234-5678", own).as_deref(),
            Some("+491512345678")
        );
        assert_eq!(
            normalize("0043 664 1234567", own).as_deref(),
            Some("+436641234567")
        );
        assert_eq!(
            normalize("0664 1234567", Some("+436601111111")).as_deref(),
            Some("+436641234567")
        );
        assert_eq!(normalize("0151 2345678", None), None);
        assert_eq!(normalize("ada.42", own), None);
        assert_eq!(normalize("123", own), None);
        assert_eq!(normalize("", own), None);
    }
}
