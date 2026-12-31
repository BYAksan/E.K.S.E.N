import base64
import io

from PIL import Image

from vision_media_agent.artwork import process_artwork_bytes

PINK = (240, 176, 222)


def _size(image):
    buffer = io.BytesIO()
    image.save(buffer, format="PNG")
    _, encoded = process_artwork_bytes(buffer.getvalue(), "16:9", trim_border=True)
    return Image.open(io.BytesIO(base64.b64decode(encoded))).size


def test_wide_flat_field_is_trimmed_with_margin():
    image = Image.new("RGB", (1280, 720), PINK)
    image.paste((20, 20, 20), (530, 250, 750, 470))
    width, height = _size(image)
    assert 220 < width < 270 and 220 < height < 270


def test_full_picture_is_kept():
    image = Image.new("RGB", (1280, 720), PINK)
    image.paste((20, 20, 20), (40, 30, 1240, 690))
    assert _size(image) == (1280, 720)


def test_solid_color_image_is_kept():
    assert _size(Image.new("RGB", (1280, 720), PINK)) == (1280, 720)
    assert _size(Image.new("RGB", (200, 200), PINK)) == (200, 200)


def test_small_image_within_proxy_bound_is_trimmed_directly():
    image = Image.new("RGB", (240, 240), PINK)
    image.paste((20, 20, 20), (70, 70, 170, 170))
    width, height = _size(image)
    assert 100 < width < 130 and 100 < height < 130


def test_tiny_content_below_min_size_is_not_trimmed():
    image = Image.new("RGB", (1280, 720), PINK)
    image.paste((20, 20, 20), (620, 340, 650, 370))
    assert _size(image) == (1280, 720)
