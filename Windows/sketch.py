"""Titles, ruled tables and pen-sketched diagrams for letters, ported from the Mac app's TypewriterBlocks.swift."""

import math
import random

from PIL import Image, ImageColor, ImageDraw

SHARP = 2  # Draw at twice the size, then shrink, for smooth lines.


def mix(paper, ink, amount):
    pairs = zip(ImageColor.getrgb(paper), ImageColor.getrgb(ink))
    return tuple(round(a + (b - a) * amount) for a, b in pairs)


def fit(draw, text, font, width):
    """Shrink, then shorten, a line until it fits."""
    for size in range(font.size, max(1, int(font.size * .6)) - 1, -1):
        smaller = font.font_variant(size=size)
        if draw.textlength(text, font=smaller) <= width:
            return text, smaller
    while text and draw.textlength(text + "…", font=smaller) > width:
        text = text[:-1]
    return text + "…", smaller


def wrap(draw, label, font, width, limit=2):
    lines = []
    for word in label.split():
        if lines and draw.textlength(lines[-1] + " " + word, font=font) <= width:
            lines[-1] += " " + word
        else:
            lines.append(word)
    return lines[:limit - 1] + [" ".join(lines[limit - 1:])] if len(lines) > limit else lines or [""]


def curve(start, control, end, steps=10):
    return [tuple((1 - t) ** 2 * a + 2 * t * (1 - t) * c + t * t * b for a, c, b in zip(start, control, end))
            for t in (step / steps for step in range(steps + 1))]


def trim(points, amount):
    """The first part of a line, by length."""
    if amount >= 1:
        return points
    left = amount * sum(map(math.dist, points, points[1:]))
    result = points[:1]
    for a, b in zip(points, points[1:]):
        length = math.dist(a, b)
        if length >= left:
            share = left / length if length else 0
            return result + [(a[0] + (b[0] - a[0]) * share, a[1] + (b[1] - a[1]) * share)]
        result.append(b)
        left -= length
    return result


def outline(shape, box, seed, unit):
    """A shape that wobbles slightly, as if drawn quickly by hand. The same seed always wobbles the same way."""
    chance = random.Random(seed)
    left, top, right, bottom = box
    middle, center = (left + right) / 2, (top + bottom) / 2

    def jitter(point, amount=1.8):
        return tuple(value + chance.uniform(-amount, amount) * unit for value in point)
    if shape == "ellipse":
        angles = [step / 28 * 2 * math.pi + .3 for step in range(29)]
        return [jitter((middle + math.cos(angle) * (right - left) / 2, center + math.sin(angle) * (bottom - top) / 2), .7)
                for angle in angles]
    if shape == "diamond":
        corners = [(middle, top - 4 * unit), (right + 6 * unit, center), (middle, bottom + 4 * unit), (left - 6 * unit, center)]
        points = [jitter(corners[0])]
        for index in range(1, 5):
            a, b = corners[index - 1], corners[index % 4]
            points += curve(points[-1], jitter(((a[0] + b[0]) / 2, (a[1] + b[1]) / 2), 2.5), jitter(b))[1:]
        return points
    r = 6 * unit
    sides = (((left + r, top), (right - r, top), (right, top)), ((right, top + r), (right, bottom - r), (right, bottom)),
             ((right - r, bottom), (left + r, bottom), (left, bottom)), ((left, bottom - r), (left, top + r), (left, top)))
    points = [jitter(sides[0][0])]
    for index, (a, b, corner) in enumerate(sides):
        points += curve(points[-1], jitter(((a[0] + b[0]) / 2, (a[1] + b[1]) / 2), 2.2), jitter(b))[1:]
        points += curve(points[-1], corner, jitter(sides[(index + 1) % 4][0], 1))[1:]
    return points


def levels(nodes, edges):
    """Longest path from the start, so arrows point forward. Arrows that loop back are ignored."""
    following = {node["id"]: [edge["to"] for edge in edges if edge["from"] == node["id"]] for node in nodes}
    order, state, forward = [], {}, []

    def visit(name):
        state[name] = "open"
        for other in following[name]:
            if state.get(other) != "open":
                forward.append((name, other))
                if other not in state:
                    visit(other)
        state[name] = "done"
        order.insert(0, name)
    reached = {edge["to"] for edge in edges}
    for name in sorted(following, key=lambda name: name in reached):  # Starting points first.
        if name not in state:
            visit(name)
    level = dict.fromkeys(following, 0)
    for name in order:
        for source, target in forward:
            if source == name:
                level[target] = max(level[target], level[source] + 1)
    return level


def arrange(block, size):
    """Return {id: box} and the drawing's size: steps flow left to right, branches stack, long chains fold into rows."""
    level = levels(block["nodes"], block["edges"])
    last = max(level.values(), default=0)
    per_row = 4 if last >= 5 else last + 1
    box_width, box_height, column_gap, row_gap = size * 10.5, size * 3.2, size * 4.2, size * 1.8
    boxes, top, width = {}, 0, box_width
    for first in range(0, last + 1, per_row):
        columns = [[name for name, value in level.items() if value == index] for index in range(first, min(first + per_row, last + 1))]
        band = max(map(len, columns)) * (box_height + row_gap) - row_gap
        for column, names in enumerate(columns):
            x, y = column * (box_width + column_gap), top + (band - len(names) * (box_height + row_gap) + row_gap) / 2
            for name in names:
                boxes[name] = (x, y, x + box_width, y + box_height)
                y += box_height + row_gap
            width = max(width, x + box_width)
        top += band + row_gap * 2.2
    return boxes, (width, top - row_gap * 2.2)


def anchors(a, b, unit):
    """Where an arrow leaves one box, how it bends, and where it enters the next."""
    ax, ay, bx, by = (a[0] + a[2]) / 2, (a[1] + a[3]) / 2, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2
    if bx < ax - 1:  # Going back: down to the next row, or around underneath.
        start = ax, a[3] + 4 * unit
        if ay < by and b[1] <= a[3]:  # From an upper branch: over the top.
            return (ax, a[1] - 4 * unit), ((ax + bx) / 2, min(a[1], b[1]) - 24 * unit), (bx, b[1] - 8 * unit)
        if b[1] > a[3]:
            return start, ((ax + bx) / 2, (a[3] + b[1]) / 2), (bx, b[1] - 6 * unit)
        return start, ((ax + bx) / 2, max(a[3], b[3]) + 34 * unit), (bx, b[3] + 8 * unit)
    if (bx - ax) * .6 >= abs(by - ay):
        start, end = (a[2] + 4 * unit, ay), (b[0] - 6 * unit, by)
    elif by >= ay:
        start, end = (ax, a[3] + 4 * unit), (bx, b[1] - 6 * unit)
    else:
        start, end = (ax, a[1] - 4 * unit), (bx, b[3] + 6 * unit)
    return start, ((start[0] + end[0]) / 2 + (end[1] - start[1]) * .12, (start[1] + end[1]) / 2 - (end[0] - start[0]) * .06), end


def canvas(width, height, paper):
    image = Image.new("RGB", (max(1, round(width)), max(1, round(height))), paper)
    return image, ImageDraw.Draw(image)


def title(block, width, font, paper, ink, progress):
    size = font.size
    image, draw = canvas(width, size * 3.1, paper)
    text, large = fit(draw, " ".join(block["text"].upper()), font.font_variant(size=round(size * 1.3)), width - size)
    start = (width - draw.textlength(text, font=large)) / 2
    draw.text((start, size * 1.1), text[:math.ceil(len(text) * progress)], font=large, fill=mix(paper, ink, .9), anchor="lm")
    if progress == 1:
        dashes = "–" * max(4, min(len(block["text"]) + 2, 40))
        draw.text((width / 2, size * 2.4), dashes, font=font.font_variant(size=round(size * .9)), fill=mix(paper, ink, .55), anchor="mm")
    return image


def table(block, width, font, paper, ink, progress):
    size, unit = font.size, font.size / 16
    rows, count = [block["columns"]] + block["rows"], max(1, len(block["columns"]))
    cell, pad = width / count, 8 * unit
    fonts = [font.font_variant(size=round(size * (.88 if index else .78))) for index in range(len(rows))]
    _, ruler = canvas(1, 1, paper)
    rows = [[wrap(ruler, text if index else text.upper(), fonts[index], cell - 2 * pad, 6) for text in row[:count]]
            for index, row in enumerate(rows)]
    heights = [size * (.7 + 1.2 * max(map(len, row), default=1)) for row in rows]
    image, draw = canvas(width, sum(heights) + 18 * unit, paper)
    top = 9 * unit
    draw.line((0, top, width, top), fill=mix(paper, ink, .7), width=round(1.3 * unit) or 1)
    for index, row in enumerate(rows):
        shown = max(0, min(1, progress * len(rows) - index))
        if not shown:
            break
        row_height = heights[index]
        y = top + sum(heights[:index]) - (1 - shown) * size * .6
        for column in range(count):
            lines = row[column] if column < len(row) else []
            for number, line in enumerate(lines):
                text, small = fit(draw, line, fonts[index], cell - 2 * pad)
                middle = y + row_height / 2 + (number - (len(lines) - 1) / 2) * size * 1.2
                draw.text((column * cell + pad, middle), text, font=small, fill=mix(paper, ink, .9 * shown), anchor="lm")
            if column:
                draw.line((column * cell, y, column * cell, y + row_height), fill=mix(paper, ink, .35 * shown), width=round(unit) or 1)
        draw.line((0, y + row_height, width, y + row_height), fill=mix(paper, ink, (.7 if index == 0 else .3) * shown),
                  width=round((1.3 if index == 0 else .8) * unit) or 1)
    return image


def diagram(block, width, font, paper, ink, progress):
    size = font.size * .8
    boxes, (across, down) = arrange(block, size)
    air = size * 1.6  # Room for wobbles, diamond tips, labels and arrows that loop back underneath.
    zoom = min(1, (width - 2 * air) / across)
    heading = font.size * 2.2 if block.get("text") else 0
    image, draw = canvas(width, heading + down * zoom + 2 * air, paper)
    if heading:
        text, heading_font = fit(draw, block["text"], font, width - 2 * air)
        line = draw.textlength(text, font=heading_font) / 2
        draw.text((width / 2, font.size * .9), text, font=heading_font, fill=mix(paper, ink, .85), anchor="mm")
        draw.line((width / 2 - line, font.size * 1.6, width / 2 + line, font.size * 1.6), fill=mix(paper, ink, .4), width=round(font.size / 16) or 1)
    left, top, unit = (width - across * zoom) / 2, heading + air, size * zoom / 13
    boxes = {name: tuple(value * zoom + (top if index % 2 else left) for index, value in enumerate(box)) for name, box in boxes.items()}
    small = font.font_variant(size=max(1, round(size * zoom)))
    tiny = font.font_variant(size=max(1, round(size * zoom * .8)))
    nodes, edges = block["nodes"], block["edges"]
    total = len(nodes) + len(edges)

    def stroke(points, strength, thickness):
        draw.line(points, fill=mix(paper, ink, strength), width=max(1, round(thickness * unit)), joint="curve")
    for index, node in enumerate(nodes):  # Boxes first, in the order they were spoken.
        amount = max(0, min(1, progress * total - index))
        if not amount:
            continue
        box = boxes[node["id"]]
        for strength, thickness, turn in ((.4, .9, 1), (.85, 1.6, 0)):
            stroke(trim(outline(node.get("shape"), box, f"{node['id']}{turn}", unit), amount), strength, thickness)
        if amount > .6:
            inside = (box[2] - box[0]) * {"diamond": .62, "ellipse": .74}.get(node.get("shape"), .86)
            lines = [fit(draw, line, small, inside) for line in wrap(draw, node["label"], small, inside)]
            for row, (line, line_font) in enumerate(lines):
                y = (box[1] + box[3]) / 2 + (row - (len(lines) - 1) / 2) * small.size * 1.2
                draw.text(((box[0] + box[2]) / 2, y), line, font=line_font, fill=mix(paper, ink, .9 * (amount - .6) / .4), anchor="mm")
    for index, edge in enumerate(edges):
        amount = max(0, min(1, progress * total - len(nodes) - index))
        if not amount or edge["from"] == edge["to"]:
            continue
        start, control, end = anchors(boxes[edge["from"]], boxes[edge["to"]], unit)
        stroke(trim(curve(start, control, end), amount), .8, 1.5)
        if amount == 1:
            angle = math.atan2(end[1] - control[1], end[0] - control[0])
            tips = [(end[0] - math.cos(angle + turn) * 9 * unit, end[1] - math.sin(angle + turn) * 9 * unit) for turn in (-.45, .45)]
            stroke([tips[0], end, tips[1]], .85, 1.5)
            if edge.get("label"):
                text, label_font = fit(draw, edge["label"], tiny, max(40 * unit, math.dist(start, end) * 1.3))
                spot = [(a + 2 * c + b) / 4 for a, c, b in zip(start, control, end)]
                spot[1] -= size * zoom * .75
                bounds = draw.textbbox(spot, text, font=label_font, anchor="mm")
                draw.rectangle(bounds, fill=paper)
                draw.text(spot, text, font=label_font, fill=mix(paper, ink, .75), anchor="mm")
    return image


def render_block(block, width, font, paper, ink, progress=1):
    """Draw a title, table or diagram. progress (0 to 1) shows it partly drawn, always at its final size."""
    large = {"title": title, "table": table, "diagram": diagram}[block["kind"]](
        block, width * SHARP, font.font_variant(size=font.size * SHARP), paper, ink, progress)
    return large.resize((width, max(1, large.height // SHARP)), Image.Resampling.BOX)
