package com.koshnarek.musecompanion;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.function.Function;

/** Pure layer formatter. A null block id represents an unavailable cell. */
final class TerrainGrid {
    record Cell(int x, int y, int z) {
        JsonObj json() { return new JsonObj().put("x", x).put("y", y).put("z", z); }
    }
    private static final String SYMBOLS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private TerrainGrid() {}

    static String render(Cell center, Cell companion, int radius, Function<Cell, String> blocks) {
        var legend = new LinkedHashMap<String, String>();
        legend.put(".", "minecraft:air");
        legend.put("@", "companion");
        legend.put("?", "unloaded");
        var symbols = new LinkedHashMap<String, String>();
        var layers = new ArrayList<String>();
        for (int y = center.y() + radius; y >= center.y() - radius; y--) {
            var rows = new ArrayList<String>();
            for (int z = center.z() - radius; z <= center.z() + radius; z++) {
                var row = new StringBuilder();
                for (int x = center.x() - radius; x <= center.x() + radius; x++) {
                    Cell cell = new Cell(x, y, z);
                    String id = blocks.apply(cell);
                    if (id == null) row.append('?');
                    else if (cell.equals(companion)) row.append('@');
                    else if (id.equals("minecraft:air")) row.append('.');
                    else {
                        String symbol = symbols.get(id);
                        if (symbol == null) {
                            if (symbols.size() >= SYMBOLS.length()) return "error: too many block types for scan legend";
                            symbol = String.valueOf(SYMBOLS.charAt(symbols.size()));
                            symbols.put(id, symbol);
                            legend.put(symbol, id);
                        }
                        row.append(symbol);
                    }
                }
                rows.add(row.toString());
            }
            layers.add(new JsonObj().put("y", y).putRaw("rows", JsonObj.array(rows)).build());
        }
        var legendJson = new JsonObj();
        legend.forEach(legendJson::put);
        return new JsonObj().putRaw("center", center.json().build()).put("radius", radius)
                .putRaw("legend", legendJson.build())
                .putRaw("layers", "[" + String.join(",", layers) + "]")
                .putRaw("companion", companion.json().build()).build();
    }

    static boolean validRadius(int radius, int max) { return radius >= 0 && radius <= max; }
    static boolean local(Cell center, Cell feet) {
        double dx = (double) center.x() - feet.x(), dy = (double) center.y() - feet.y(),
                dz = (double) center.z() - feet.z();
        return dx * dx + dy * dy + dz * dz <= 16 * 16;
    }
}
