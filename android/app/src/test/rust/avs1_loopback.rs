use animevault_core::sync_crypto::{open_envelope, seal_envelope_v2, EnvelopeKind, VERSION_V2};
use std::fs;

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<_> = std::env::args_os().skip(1).collect();
    let [operation, input, output] = args.as_slice() else {
        return Err("expected operation, input path, and output path".into());
    };
    let bytes = fs::read(input)?;
    let key = std::array::from_fn(|index| index as u8);
    let result = if operation == "seal-bundle" {
        seal_envelope_v2(
            &key,
            EnvelopeKind::HubBundle,
            1,
            1_700_000_000,
            "rust-łódź",
            None,
            &bytes,
        )?
    } else if operation == "open-delta" {
        let opened = open_envelope(&bytes, &key, EnvelopeKind::ClientDelta, 0)?;
        assert_eq!(opened.header.version, VERSION_V2);
        assert_eq!(opened.header.sequence, 1);
        opened.payload
    } else {
        return Err("unknown loopback operation".into());
    };
    fs::write(output, result)?;
    Ok(())
}
