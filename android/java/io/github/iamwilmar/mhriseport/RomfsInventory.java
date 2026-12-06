package io.github.iamwilmar.mhriseport;

import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

// Inventário automático do RomFS (2026-12-06, Step 0 do patch de performance nos arquivos do
// jogo): na abertura da tela pré-jogo, escreve <dados>/romfs-inventario.txt com a lista de
// arquivos + tamanhos de nativeNXx64/arc/NX/ e nativeNXx64/etc/ e os primeiros 16 bytes (hex)
// de patch_001.pak, do primeiro sNNNN.arc e do primeiro .tex. Sem UI: só o arquivo e um log.
// O jogador manda esse arquivo para a Pipa, que usa ele para montar o patch — sem ele, o
// patch nos arquivos do jogo não sai do papel (só há o ExeFS na VM, não o RomFS).
// Nunca quebra o arranque: qualquer erro só deixa o arquivo sem escrever (ou parcial) e um
// log; roda numa thread de fundo para nem encostar no tempo de abertura da tela.
final class RomfsInventory {
    private static final String TAG = "RE6";
    private static final String NAME = "romfs-inventario.txt";
    private static final int MAX_FILES = 20000;  // teto por pasta (não deve chegar lá)
    private static final int MAX_DEPTH = 8;  // como o DumpScanner: um link simbólico em loop não afunda a pilha
    private static boolean truncated;  // a lista bateu no teto (só vale durante um write(); write é synchronized)
    private static final Pattern STAGE_ARC = Pattern.compile("(?i)^s[0-9]+\\.arc$");
    private static final Pattern TEX = Pattern.compile("(?i)\\.tex$");

    private RomfsInventory() {}

    static synchronized void write(File data, File game, String romfsPath) {
        if (data == null) return;
        try {
            truncated = false;
            StringBuilder out = new StringBuilder();
            out.append("# Inventário do RomFS — Resident Evil 6 (gerado na abertura do app)\n");
            out.append("# Pasta do jogo: ").append(game != null ? game.getPath() : "(não escolhida)").append('\n');
            out.append("# Pasta de dados: ").append(data.getPath()).append('\n');
            File romfs = resolveRomfs(game, romfsPath);
            out.append("# RomFS: ").append(romfs != null ? romfs.getPath()
                    : "(não localizado — sem nativeNXx64/serial.srt)").append('\n');
            out.append("# Gerado em: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date())).append('\n');
            if (romfs != null) {
                File arcDir = new File(romfs, "nativeNXx64/arc/NX");
                File etcDir = new File(romfs, "nativeNXx64/etc");
                List<String> arcFiles = new ArrayList<>();
                List<String> etcFiles = new ArrayList<>();
                out.append("\n# [1] nativeNXx64/arc/NX/ — caminho relativo e tamanho em bytes\n");
                long arcBytes = list(arcDir, "", 0, arcFiles, out);
                out.append("# total: ").append(arcFiles.size()).append(" arquivos, ")
                        .append(arcBytes).append(" bytes\n");
                out.append("\n# [2] nativeNXx64/etc/ — caminho relativo e tamanho em bytes\n");
                long etcBytes = list(etcDir, "", 0, etcFiles, out);
                out.append("# total: ").append(etcFiles.size()).append(" arquivos, ")
                        .append(etcBytes).append(" bytes\n");
                out.append("\n# [3] Primeiros 16 bytes (hex)\n");
                headPatchPak(romfs, out);
                headFirst(arcDir, arcFiles, STAGE_ARC, "primeiro sNNNN.arc", out);
                headFirst(etcDir, etcFiles, TEX, "primeiro .tex", out);
            } else {
                out.append("\n# (sem RomFS, nada a listar)\n");
            }
            File tmp = new File(data, NAME + ".tmp");
            try (FileWriter w = new FileWriter(tmp)) {
                w.write(out.toString());
            }
            if (!tmp.renameTo(new File(data, NAME))) throw new IOException("rename falhou");
            Log.i(TAG, "romfs-inventario.txt escrito em " + new File(data, NAME).getPath());
        } catch (Exception e) {
            Log.w(TAG, "romfs-inventario.txt não foi escrito: " + e);
        }
    }

    // A RomFS é a pasta com nativeNXx64/serial.srt: a do rutas.txt (DumpScanner), ou a pasta
    // do jogo quando o rutas.txt ainda não existe (primeira abertura).
    private static File resolveRomfs(File game, String romfsPath) {
        if (romfsPath != null && new File(romfsPath, Game.ROMFS_MARKER).isFile())
            return new File(romfsPath);
        if (game != null && new File(game, Game.ROMFS_MARKER).isFile()) return game;
        return null;
    }

    // Lista a pasta recursivamente, ordenada, um arquivo por linha ("relativo tamanho"); devolve
    // o total de bytes. Os relativos vão para `collected`, na mesma ordem (o "primeiro" de cada
    // tipo é o menor caminho relativo).
    private static long list(File dir, String rel, int depth, List<String> collected, StringBuilder out) {
        if (truncated || depth > MAX_DEPTH) return 0;
        if (!dir.isDirectory()) {
            out.append("# pasta não encontrada: ").append(dir.getPath()).append('\n');
            return 0;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            out.append("# não foi possível ler: ").append(dir.getPath()).append('\n');
            return 0;
        }
        Arrays.sort(children, Comparator.comparing(File::getName));
        long bytes = 0;
        for (File child : children) {
            if (truncated) break;
            String childRel = rel + child.getName();
            if (child.isDirectory()) {
                bytes += list(child, childRel + "/", depth + 1, collected, out);
            } else if (child.isFile()) {
                if (collected.size() >= MAX_FILES) {
                    truncated = true;
                    out.append("# ... (limite de ").append(MAX_FILES).append(" arquivos — lista cortada)\n");
                    break;
                }
                collected.add(childRel);
                bytes += child.length();
                out.append(childRel).append(' ').append(child.length()).append('\n');
            }
        }
        return bytes;
    }

    // patch_001.pak: procurado na raiz do RomFS, em nativeNXx64/ e em nativeNXx64/update/ —
    // registra onde foi achado (ou que não foi achado em nenhum dos três).
    private static void headPatchPak(File romfs, StringBuilder out) {
        String[] places = {"patch_001.pak", "nativeNXx64/patch_001.pak", "nativeNXx64/update/patch_001.pak"};
        for (String place : places) {
            File f = new File(romfs, place);
            if (f.isFile()) {
                out.append("patch_001.pak: encontrado em ").append(place).append(" — ")
                        .append(headHex(f)).append('\n');
                return;
            }
        }
        out.append("patch_001.pak: não encontrado (procurado na raiz do RomFS, em nativeNXx64/ ")
                .append("e em nativeNXx64/update/)\n");
    }

    // O primeiro arquivo da lista cujo NOME casa com o padrão (sNNNN.arc, .tex): o menor caminho
    // relativo, pois a lista já vem ordenada.
    private static void headFirst(File dir, List<String> relPaths, Pattern namePattern,
                                  String label, StringBuilder out) {
        for (String rel : relPaths) {
            if (namePattern.matcher(new File(rel).getName()).find()) {
                out.append(label).append(": ").append(rel).append(" — ")
                        .append(headHex(new File(dir, rel))).append('\n');
                return;
            }
        }
        out.append(label).append(": não encontrado\n");
    }

    // Os primeiros 16 bytes em hex ("50 41 4B ..."); vazio ou ilegível, diz isso em vez de quebrar.
    private static String headHex(File f) {
        byte[] buf = new byte[16];
        int n;
        try (FileInputStream in = new FileInputStream(f)) {
            n = in.read(buf);
        } catch (IOException e) {
            return "(não foi possível ler: " + e + ")";
        }
        if (n <= 0) return "(vazio)";
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) hex.append(' ');
            hex.append(String.format(Locale.US, "%02X", buf[i] & 0xff));
        }
        if (n < 16) hex.append(" (só ").append(n).append(" bytes)");
        return hex.toString();
    }
}
