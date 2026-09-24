"""Generate the Barcelona H3 service area from ESA WorldCover 2021 v200."""
import argparse
import json
from pathlib import Path

import h3
import numpy as np
import rasterio
from rasterio.features import geometry_mask
from rasterio.windows import Window, from_bounds

BOUNDS = h3.LatLngPoly([(41.28, 1.99), (41.28, 2.32), (41.51, 2.32), (41.51, 1.99)])
MAX_WORKERS = 16
BUILT_UP, WATER = 50, 80


def coverage(raster, cell):
    boundary = [(lng, lat) for lat, lng in h3.cell_to_boundary(cell)]
    xs, ys = zip(*boundary)
    extent = from_bounds(min(xs), min(ys), max(xs), max(ys), raster.transform)
    window = extent.round_offsets().round_lengths()
    values = raster.read(1, window=window)
    polygon = {"type": "Polygon", "coordinates": [boundary + [boundary[0]]]}
    mask = geometry_mask([polygon], values.shape, raster.window_transform(window), invert=True)
    pixels = values[mask]
    return np.array([np.count_nonzero(pixels == BUILT_UP), np.count_nonzero(pixels == WATER),
                     np.count_nonzero(np.isin(pixels, [10, 20])), pixels.size])


def select_parents(raster):
    eligible = {}
    for parent in h3.polygon_to_cells(BOUNDS, 7):
        children = np.array([coverage(raster, child) for child in h3.cell_to_children(parent, 8)])
        outline = coverage(raster, parent)
        combined = children.sum(axis=0)
        built, water, trees = outline[:3] / outline[3]
        child_built, child_water, child_trees = combined[:3] / combined[3]
        if (min(built, child_built) >= .62 and max(water, child_water) <= .006
                and max(trees, child_trees) <= .30
                and (children[:, 0] / children[:, 3]).min() >= .30
                and (children[:, 1] / children[:, 3]).max() <= .025):
            eligible[parent] = min(built, child_built), max(water, child_water)

    center = h3.latlng_to_cell(41.394, 2.163, 7)
    if center not in eligible:
        raise ValueError("The central Barcelona hex does not meet the urban coverage limits")
    selected = [center]
    frontier = set(h3.grid_disk(center, 1))
    while len(selected) < MAX_WORKERS:
        adjacent = frontier.intersection(eligible).difference(selected)
        if not adjacent:
            raise ValueError(f"Only {len(selected)} connected urban hexes found")
        parent = max(adjacent, key=lambda cell: (eligible[cell][0], cell))
        selected.append(parent)
        frontier.update(h3.grid_disk(parent, 1))
    return [(parent, *eligible[parent]) for parent in selected]


def snap_to_built_pixel(raster, lat, lng, child):
    row, col = raster.index(lng, lat)
    # Search within approximately 165 metres, staying inside the same H3 child.
    radius = 20
    window = Window(col - radius, row - radius, 2 * radius + 1, 2 * radius + 1)
    values = raster.read(1, window=window)
    rows, cols = np.where(values == BUILT_UP)
    distances = ((rows - radius) * 9.3) ** 2 + ((cols - radius) * 7) ** 2
    for index in distances.argsort(kind="stable"):
        if distances[index] > 165 ** 2:
            break
        x, y = raster.xy(row + int(rows[index]) - radius, col + int(cols[index]) - radius)
        if h3.latlng_to_cell(y, x, 8) == child:
            return [round(y, 7), round(x, 7)]
    return None


def urban_points(raster, parent):
    points = []
    for child in sorted(h3.cell_to_children(parent, 8)):
        polygon = h3.LatLngPoly(h3.cell_to_boundary(child))
        locations = []
        for sample in sorted(h3.polygon_to_cells(polygon, 9)):
            lat, lng = h3.cell_to_latlng(sample)
            point = snap_to_built_pixel(raster, lat, lng, child)
            if point is not None and point not in locations:
                locations.append(point)
        if not locations:
            raise ValueError(f"No built-up pixels sampled in {child}")
        points.extend(locations)
    return points


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("raster", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    with rasterio.open(args.raster) as raster:
        areas = [
            {"parent": parent, "builtFraction": round(built, 6), "waterFraction": round(water, 6),
             "points": urban_points(raster, parent)}
            for parent, built, water in select_parents(raster)
        ]
    with args.output.open("w", encoding="utf-8") as output:
        output.write("[\n")
        output.write(",\n".join("  " + json.dumps(area, separators=(",", ":")) for area in areas))
        output.write("\n]\n")


if __name__ == "__main__":
    main()
