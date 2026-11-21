use base64::{Engine, engine::general_purpose::STANDARD};
use rmcp::model::ContentBlock;

pub(crate) const MAX_IMAGE_BYTES: usize = 5 * 1024 * 1024;

fn mime_type(bytes: &[u8]) -> Option<&'static str> {
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        Some("image/png")
    } else if bytes.starts_with(b"\xff\xd8\xff") {
        Some("image/jpeg")
    } else if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        Some("image/gif")
    } else if bytes.starts_with(b"BM") {
        Some("image/bmp")
    } else if bytes.starts_with(b"RIFF") && bytes.get(8..12) == Some(b"WEBP") {
        Some("image/webp")
    } else {
        None
    }
}

pub(crate) fn content(bytes: &[u8]) -> Result<ContentBlock, &'static str> {
    if bytes.len() > MAX_IMAGE_BYTES {
        return Err("Image exceeds the 5 MiB limit.");
    }
    let mime = mime_type(bytes).ok_or("Unsupported image. Use PNG, JPEG, GIF, BMP or WebP.")?;
    // The MCP image block carries the original file bytes, including orientation metadata.
    Ok(ContentBlock::image(STANDARD.encode(bytes), mime))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identifies_supported_formats_by_signature() {
        for (bytes, mime) in [
            (&b"\x89PNG\r\n\x1a\n"[..], "image/png"),
            (&b"\xff\xd8\xff"[..], "image/jpeg"),
            (&b"GIF87a"[..], "image/gif"),
            (&b"GIF89a"[..], "image/gif"),
            (&b"BM"[..], "image/bmp"),
            (&b"RIFF\x00\x00\x00\x00WEBP"[..], "image/webp"),
        ] {
            assert_eq!(mime_type(bytes), Some(mime));
        }
        for invalid in [
            &b""[..],
            &b"GIF86a"[..],
            &b"RIFF....WAVE"[..],
            &b"<svg/>"[..],
        ] {
            assert!(content(invalid).is_err());
        }
    }

    #[test]
    fn returns_native_mcp_image_with_original_bytes() {
        let png = STANDARD
            .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aQM0AAAAASUVORK5CYII=")
            .unwrap();
        let result = serde_json::to_value(content(&png).unwrap()).unwrap();
        assert_eq!(result["type"], "image");
        assert_eq!(result["mimeType"], "image/png");
        assert!(
            result.get("text").is_none(),
            "image bytes must not be returned in a text block",
        );
        assert_eq!(
            STANDARD.decode(result["data"].as_str().unwrap()).unwrap(),
            png
        );
    }

    #[test]
    fn rejects_oversize_image_even_when_header_is_recognized() {
        let mut bytes = vec![0; MAX_IMAGE_BYTES + 1];
        bytes[..3].copy_from_slice(b"\xff\xd8\xff");
        assert_eq!(
            content(&bytes).unwrap_err(),
            "Image exceeds the 5 MiB limit."
        );
    }
}
