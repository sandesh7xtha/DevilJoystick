import sys
from pathlib import Path

from PIL import Image, ImageDraw


def create_icon(size: int) -> Image.Image:
    image = Image.new("RGBA", (size, size), "#17101f")
    draw = ImageDraw.Draw(image)
    scale = size / 100

    def point(x: float, y: float) -> tuple[int, int]:
        return round(x * scale), round(y * scale)

    draw.polygon([point(26, 34), point(32, 8), point(47, 31)], fill="#ff647f")
    draw.polygon([point(53, 31), point(68, 8), point(74, 34)], fill="#ff647f")
    draw.rounded_rectangle(
        [point(18, 30), point(82, 75)],
        radius=round(18 * scale),
        fill="#d9c8ff",
    )
    draw.rounded_rectangle(
        [point(29, 42), point(48, 47)],
        radius=round(2 * scale),
        fill="#17101f",
    )
    draw.rounded_rectangle(
        [point(36, 35), point(41, 54)],
        radius=round(2 * scale),
        fill="#17101f",
    )
    for x, y in ((63, 40), (70, 47), (63, 54), (56, 47)):
        radius = 2.5 * scale
        draw.ellipse(
            [round(x * scale - radius), round(y * scale - radius),
             round(x * scale + radius), round(y * scale + radius)],
            fill="#7b4ee4",
        )
    return image


def main() -> None:
    output = Path(sys.argv[1])
    output.mkdir(parents=True, exist_ok=True)
    for filename, size in (
        ("StoreLogo.png", 50),
        ("Square44x44Logo.png", 44),
        ("Square150x150Logo.png", 150),
    ):
        create_icon(size).save(output / filename)


if __name__ == "__main__":
    main()
