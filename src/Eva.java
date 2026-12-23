import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Eva {

     static final Map<String, String> CHARSETS = new LinkedHashMap<>();
     static {
          CHARSETS.put("standard", " .:-=+*#%@");
          CHARSETS.put("detailed", " .'`^\",:;Il!i><~+_-?][}{1)(|\\/tfjrxnuvczXYUJCLQ0OZmwqpdbkhao*#MW&8%B@$");
          CHARSETS.put("blocks",   " ░▒▓█");
          CHARSETS.put("minimal",  " .oO@");
     }

     private static final Set<String> IMAGE_EXTENSIONS = new HashSet<>(
             Arrays.asList("jpg", "jpeg", "png", "bmp", "wbmp")
     );

     private static final Set<String> VIDEO_EXTENSIONS = new HashSet<>(
             Arrays.asList("mp4", "m4v", "mov", "mkv", "webm", "avi", "flv", "wmv", "gif")
     );

     public enum ColorMode {
          TRUECOLOR("24-bit Color"),
          MONO_WHITE("Monochrome White"),
          MONO_GREEN("Phosphor Green");

          final String label;

          ColorMode(String label) {
               this.label = label;
          }

          @Override
          public String toString() {
               return label;
          }
     }

     public static class RenderConfig {
          public int width = 100;
          public double fpsOverride = 0.0;
          public ColorMode colorMode = ColorMode.TRUECOLOR;
          public String charsetName = "standard";
          public boolean invert = false;
          public boolean loop = false;
          public double aspectRatio = 0.50;
          public boolean guiMode = false;
          public boolean demoMode = false;
          public String outputTxtPath = null;
          public int rotationTurns = 0;

          public String getCharset() {
               return CHARSETS.getOrDefault(charsetName, CHARSETS.get("standard"));
          }

          public RenderConfig copy() {
               RenderConfig c = new RenderConfig();
               c.width = this.width;
               c.fpsOverride = this.fpsOverride;
               c.colorMode = this.colorMode;
               c.charsetName = this.charsetName;
               c.invert = this.invert;
               c.loop = this.loop;
               c.aspectRatio = this.aspectRatio;
               c.guiMode = this.guiMode;
               c.demoMode = this.demoMode;
               c.outputTxtPath = this.outputTxtPath;
               c.rotationTurns = this.rotationTurns;
               return c;
          }
     }

     public record AsciiFrame(int cols, int rows, char[] chars, int[] rgb, byte[] rawRgb) {

          public String toAnsiString(RenderConfig config) {
               int estimatedCapacity = cols * rows * (config.colorMode == ColorMode.TRUECOLOR ? 16 : 2) + rows * 4 + 32;
               StringBuilder sb = new StringBuilder(estimatedCapacity);

               if (config.colorMode == ColorMode.MONO_GREEN) {
                    sb.append("\u001B[38;2;74;222;128m");
               }

               int lastRgb = -1;
               int idx = 0;
               for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++, idx++) {
                         char ch = chars[idx];
                         if (config.colorMode == ColorMode.TRUECOLOR) {
                              if (ch == ' ') {
                                   sb.append(' ');
                              } else {
                                   int pixelRgb = rgb[idx];
                                   if (pixelRgb != lastRgb) {
                                        int red   = (pixelRgb >> 16) & 0xFF;
                                        int green = (pixelRgb >> 8)  & 0xFF;
                                        int blue  =  pixelRgb        & 0xFF;
                                        sb.append("\u001B[38;2;")
                                                .append(red).append(';')
                                                .append(green).append(';')
                                                .append(blue).append('m');
                                        lastRgb = pixelRgb;
                                   }
                                   sb.append(ch);
                              }
                         } else {
                              sb.append(ch);
                         }
                    }
                    if (r < rows - 1) {
                         sb.append('\n');
                    }
               }
               sb.append("\u001B[0m");
               return sb.toString();
          }

          public String toPlainText() {
               StringBuilder sb = new StringBuilder((cols + 1) * rows);
               for (int r = 0; r < rows; r++) {
                    sb.append(chars, r * cols, cols);
                    if (r < rows - 1) {
                         sb.append(System.lineSeparator());
                    }
               }
               return sb.toString();
          }
     }

     public static class AsciiConverter {

          public static int computeRows(int srcWidth, int srcHeight, int targetCols, double aspectRatio) {
               if (srcWidth <= 0 || srcHeight <= 0) {
                    return Math.max(1, (int) Math.round(targetCols * 0.5 * aspectRatio));
               }
               double scaled = ((double) srcHeight / (double) srcWidth) * targetCols * aspectRatio;
               return Math.max(1, (int) Math.round(scaled));
          }

          public static AsciiFrame fromBufferedImage(BufferedImage image, RenderConfig config) {
               if (config.rotationTurns != 0) {
                    image = rotateTurns(image, config.rotationTurns);
               }
               int imgW = image.getWidth();
               int imgH = image.getHeight();
               int cols = Math.max(8, config.width);
               int rows = computeRows(imgW, imgH, cols, config.aspectRatio);

               byte[] rawRgb = new byte[cols * rows * 3];
               int rawIdx = 0;

               for (int row = 0; row < rows; row++) {
                    int y0 = (int) ((long) row * imgH / rows);
                    int y1 = (int) ((long) (row + 1) * imgH / rows);
                    if (y1 <= y0) y1 = Math.min(imgH, y0 + 1);

                    for (int col = 0; col < cols; col++) {
                         int x0 = (int) ((long) col * imgW / cols);
                         int x1 = (int) ((long) (col + 1) * imgW / cols);
                         if (x1 <= x0) x1 = Math.min(imgW, x0 + 1);

                         long sumR = 0, sumG = 0, sumB = 0;
                         int count = 0;

                         for (int y = y0; y < y1; y++) {
                              for (int x = x0; x < x1; x++) {
                                   int argb = image.getRGB(x, y);
                                   int a = argb >>> 24;
                                   int under = (config.invert ? 255 : 0) * (255 - a);
                                   sumR += (((argb >> 16) & 0xFF) * a + under) / 255;
                                   sumG += (((argb >> 8)  & 0xFF) * a + under) / 255;
                                   sumB += (( argb        & 0xFF) * a + under) / 255;
                                   count++;
                              }
                         }

                         int r = count > 0 ? (int) (sumR / count) : 0;
                         int g = count > 0 ? (int) (sumG / count) : 0;
                         int b = count > 0 ? (int) (sumB / count) : 0;

                         rawRgb[rawIdx++] = (byte) r;
                         rawRgb[rawIdx++] = (byte) g;
                         rawRgb[rawIdx++] = (byte) b;
                    }
               }

               return fromRawRgb(rawRgb, cols, rows, config, false);
          }

          public static AsciiFrame fromRawRgb(byte[] rgb24, int cols, int rows, RenderConfig config, boolean copyBuffer) {
               int total = cols * rows;
               char[] chars = new char[total];
               int[] rgb = new int[total];
               String ramp = config.getCharset();
               int maxRampIdx = ramp.length() - 1;
               boolean invert = config.invert;

               for (int i = 0, bIdx = 0; i < total; i++, bIdx += 3) {
                    int r = rgb24[bIdx]     & 0xFF;
                    int g = rgb24[bIdx + 1] & 0xFF;
                    int b = rgb24[bIdx + 2] & 0xFF;

                    double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                    if (invert) {
                         lum = 255.0 - lum;
                    }

                    int rampIdx = Math.clamp(Math.round((lum / 255.0) * maxRampIdx), 0, maxRampIdx);
                    chars[i] = ramp.charAt(rampIdx);
                    rgb[i] = (r << 16) | (g << 8) | b;
               }

               byte[] storedRaw = copyBuffer ? Arrays.copyOf(rgb24, total * 3) : rgb24;
               return new AsciiFrame(cols, rows, chars, rgb, storedRaw);
          }

          public static AsciiFrame remapFrame(AsciiFrame frame, RenderConfig config) {
               return fromRawRgb(frame.rawRgb(), frame.cols(), frame.rows(), config, false);
          }

          public static AsciiFrame generateDemoFrame(int cols, int rows, double timeSec, RenderConfig config) {
               byte[] rawRgb = new byte[cols * rows * 3];
               int idx = 0;
               int turns = Math.floorMod(config.rotationTurns, 4);

               for (int y = 0; y < rows; y++) {
                    double cellY = (double) y / rows * 2.0 - 1.0;
                    for (int x = 0; x < cols; x++) {
                         double cellX = (double) x / cols * 2.0 - 1.0;

                         // map the screen position back to the unrotated pattern (clockwise turns)
                         double nx = switch (turns) { case 1 -> cellY; case 2 -> -cellX; case 3 -> -cellY; default -> cellX; };
                         double ny = switch (turns) { case 1 -> -cellX; case 2 -> -cellY; case 3 -> cellX; default -> cellY; };

                         double v1 = Math.sin(nx * 3.5 + timeSec * 1.8);
                         double v2 = Math.sin(ny * 3.5 - timeSec * 1.3);
                         double v3 = Math.sin((nx + ny) * 2.8 + timeSec * 1.1);
                         double dist = Math.sqrt(nx * nx + ny * ny);
                         double v4 = Math.sin(dist * 7.0 - timeSec * 3.0);

                         double combined = (v1 + v2 + v3 + v4) * 0.25;
                         double norm = (combined + 1.0) * 0.5;

                         int r = (int) (Math.sin(norm * Math.PI * 2.0 + 0.0) * 127 + 128);
                         int g = (int) (Math.sin(norm * Math.PI * 2.0 + 2.1) * 127 + 128);
                         int b = (int) (Math.sin(norm * Math.PI * 2.0 + 4.2) * 127 + 128);

                         double glow = Math.max(0.15, 1.0 - dist * 0.45);
                         rawRgb[idx++] = (byte) Math.min(255, (int) (r * glow));
                         rawRgb[idx++] = (byte) Math.min(255, (int) (g * glow));
                         rawRgb[idx++] = (byte) Math.min(255, (int) (b * glow));
                    }
               }
               return fromRawRgb(rawRgb, cols, rows, config, false);
          }
     }

     public record VideoMetadata(int width, int height, double fps, double durationSec) {
     }

     public static class FfmpegDecoder {

          private static Boolean cachedAvailability = null;

          public static boolean isFfmpegAvailable() {
               if (cachedAvailability != null) {
                    return cachedAvailability;
               }
               try {
                    Process p = new ProcessBuilder("ffmpeg", "-version")
                            .redirectErrorStream(true)
                            .start();
                    try (InputStream is = p.getInputStream()) {
                         is.readAllBytes();
                    }
                    cachedAvailability = (p.waitFor() == 0);
               } catch (Exception e) {
                    cachedAvailability = false;
               }
               return cachedAvailability;
          }

          public static VideoMetadata probe(Path videoPath) {
               int width = 1280;
               int height = 720;
               double fps = 24.0;
               double duration = -1.0;

               try {
                    Process p = startFfprobe(videoPath);

                    double avgFps = -1.0;
                    double rFps = -1.0;
                    int rotation = 0;

                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                         String line;
                         while ((line = br.readLine()) != null) {
                              int eq = line.indexOf('=');
                              if (eq <= 0) continue;
                              String key = line.substring(0, eq).trim();
                              String val = line.substring(eq + 1).trim();
                              switch (key) {
                                   case "width" -> width = parseIntSafe(val, width);
                                   case "height" -> height = parseIntSafe(val, height);
                                   case "avg_frame_rate" -> avgFps = parseFpsFraction(val);
                                   case "r_frame_rate" -> rFps = parseFpsFraction(val);
                                   case "duration" -> duration = parseDoubleSafe(val, duration);
                                   case "rotation" -> rotation = parseIntSafe(val, 0);
                              }
                         }
                    }
                    p.waitFor();

                    if (avgFps > 0.5 && avgFps <= 240.0) {
                         fps = avgFps;
                    } else if (rFps > 0.5 && rFps <= 240.0) {
                         fps = rFps;
                    }
                    if (Math.abs(rotation) % 180 == 90) {
                         return new VideoMetadata(height, width, fps, duration);
                    }
                    return new VideoMetadata(width, height, fps, duration);
               } catch (Exception ignored) {
               }

               try {
                    ProcessBuilder pb = new ProcessBuilder(
                            "ffmpeg", "-hide_banner", "-i", videoPath.toAbsolutePath().toString()
                    );
                    pb.redirectErrorStream(true);
                    Process p = pb.start();
                    StringBuilder out = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                         String line;
                         while ((line = br.readLine()) != null) {
                              out.append(line).append('\n');
                         }
                    }
                    p.waitFor();
                    String text = out.toString();

                    Matcher dimM = Pattern.compile("Stream #.*Video:.*?(\\d{2,5})x(\\d{2,5})").matcher(text);
                    if (dimM.find()) {
                         width = parseIntSafe(dimM.group(1), width);
                         height = parseIntSafe(dimM.group(2), height);
                    }
                    Matcher fpsM = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*fps").matcher(text);
                    if (fpsM.find()) {
                         double parsed = parseDoubleSafe(fpsM.group(1), fps);
                         if (parsed > 0.5 && parsed <= 240.0) fps = parsed;
                    }
               } catch (Exception ignored) {
               }

               return new VideoMetadata(width, height, fps, duration);
          }

          private static Process startFfprobe(Path videoPath) throws IOException {
               return new ProcessBuilder(
                       "ffprobe", "-v", "error",
                       "-select_streams", "v:0",
                       "-show_entries", "stream=width,height,avg_frame_rate,r_frame_rate,duration:stream_side_data=rotation",
                       "-of", "default=noprint_wrappers=1",
                       videoPath.toAbsolutePath().toString())
                       .redirectErrorStream(true)
                       .start();
          }

          public static Process startRawRgbStream(Path videoPath, int cols, int rows, double targetFps, int rotationTurns, double startSec) throws IOException {
               List<String> cmd = new ArrayList<>();
               cmd.add("ffmpeg");
               cmd.add("-hide_banner");
               cmd.add("-loglevel");
               cmd.add("error");
               if (startSec > 0.0) {
                    cmd.add("-ss");
                    cmd.add(String.format(Locale.US, "%.6f", startSec));
               }
               cmd.add("-i");
               cmd.add(videoPath.toAbsolutePath().toString());

               StringBuilder vf = new StringBuilder();
               if (targetFps > 0.0) {
                    vf.append(String.format(Locale.US, "fps=%.6f,", targetFps));
               }
               int turns = Math.floorMod(rotationTurns, 4);
               if (turns == 1) {
                    vf.append("transpose=1,");
               } else if (turns == 2) {
                    vf.append("hflip,vflip,");
               } else if (turns == 3) {
                    vf.append("transpose=2,");
               }
               vf.append("scale=").append(cols).append(':').append(rows).append(":flags=area");

               cmd.add("-vf");
               cmd.add(vf.toString());
               cmd.add("-f");
               cmd.add("rawvideo");
               cmd.add("-pix_fmt");
               cmd.add("rgb24");
               cmd.add("-");

               ProcessBuilder pb = new ProcessBuilder(cmd);
               pb.redirectError(ProcessBuilder.Redirect.DISCARD);
               return pb.start();
          }

          public static boolean readFully(InputStream in, byte[] buffer) throws IOException {
               int offset = 0;
               int remaining = buffer.length;
               while (remaining > 0) {
                    int read = in.read(buffer, offset, remaining);
                    if (read == -1) {
                         return false;
                    }
                    offset += read;
                    remaining -= read;
               }
               return true;
          }

          private static double parseFpsFraction(String val) {
               if (val == null || val.isEmpty() || "0/0".equals(val) || "N/A".equalsIgnoreCase(val)) {
                    return -1.0;
               }
               try {
                    if (val.contains("/")) {
                         String[] parts = val.split("/");
                         double num = Double.parseDouble(parts[0]);
                         double den = Double.parseDouble(parts[1]);
                         return den > 0 ? num / den : -1.0;
                    }
                    return Double.parseDouble(val);
               } catch (NumberFormatException e) {
                    return -1.0;
               }
          }

          private static int parseIntSafe(String s, int fallback) {
               try { return Integer.parseInt(s); } catch (Exception e) { return fallback; }
          }

          private static double parseDoubleSafe(String s, double fallback) {
               try { return Double.parseDouble(s); } catch (Exception e) { return fallback; }
          }
     }

     public static String getExtension(Path path) {
          String name = path.getFileName().toString();
          int dot = name.lastIndexOf('.');
          return dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
     }

     public static boolean isImageFile(Path path) {
          return IMAGE_EXTENSIONS.contains(getExtension(path));
     }

     public static boolean isVideoFile(Path path) {
          return VIDEO_EXTENSIONS.contains(getExtension(path));
     }

     static BufferedImage readImage(Path path) throws IOException {
          BufferedImage img = ImageIO.read(path.toFile());
          if (img == null) {
               return null;
          }
          return rotate(img, readExifOrientation(path));
     }

     static BufferedImage rotate(BufferedImage src, int orientation) {
          int turns = switch (orientation) {
               case 3 -> 2;
               case 6 -> 1;
               case 8 -> 3;
               default -> 0;
          };
          return rotateTurns(src, turns);
     }

     static BufferedImage rotateTurns(BufferedImage src, int turns) {
          int normalized = Math.floorMod(turns, 4);
          if (normalized == 0) return src;
          int w = src.getWidth(), h = src.getHeight();
          boolean swap = normalized % 2 == 1;
          BufferedImage dst = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_ARGB);
          AffineTransform t = new AffineTransform();
          t.translate(dst.getWidth() / 2.0, dst.getHeight() / 2.0);
          t.quadrantRotate(normalized);
          t.translate(-w / 2.0, -h / 2.0);
          Graphics2D g = dst.createGraphics();
          g.drawImage(src, t, null);
          g.dispose();
          return dst;
     }

     private static int readExifOrientation(Path path) {
          try (InputStream in = new BufferedInputStream(Files.newInputStream(path))) {
               if (in.read() != 0xFF || in.read() != 0xD8) {
                    return 1;
               }
               while (true) {
                    int b = in.read();
                    if (b == -1) return 1;
                    if (b != 0xFF) continue;
                    int marker;
                    do {
                         marker = in.read();
                         if (marker == -1) return 1;
                    } while (marker == 0xFF);

                    if (marker == 0xDA || marker == 0xD9) {
                         return 1;
                    }
                    if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                         continue;
                    }

                    int hi = in.read();
                    int lo = in.read();
                    if (hi == -1 || lo == -1) return 1;
                    int segLen = ((hi << 8) | lo) - 2;
                    if (segLen < 0) return 1;

                    if (marker == 0xE1 && segLen >= 14) {
                         byte[] data = in.readNBytes(segLen);
                         if (data.length == segLen
                                 && data[0] == 'E' && data[1] == 'x' && data[2] == 'i'
                                 && data[3] == 'f' && data[4] == 0 && data[5] == 0) {
                              return parseTiffOrientation(data);
                         }
                    } else {
                         in.skipNBytes(segLen);
                    }
               }
          } catch (Exception ignored) {
               return 1;
          }
     }

     private static int parseTiffOrientation(byte[] data) {
          if (6 + 8 > data.length) return 1;
          boolean littleEndian;
          if (data[6] == 'I' && data[6 + 1] == 'I') {
               littleEndian = true;
          } else if (data[6] == 'M' && data[6 + 1] == 'M') {
               littleEndian = false;
          } else {
               return 1;
          }

          if (readU16(data, 6 + 2, littleEndian) != 42) return 1;
          long ifdOffset = readU32(data, littleEndian);
          if (ifdOffset < 8 || 6 + ifdOffset + 2 > data.length) return 1;

          int ifdPos = (int) (6 + ifdOffset);
          int entryCount = readU16(data, ifdPos, littleEndian);
          int pos = ifdPos + 2;

          for (int i = 0; i < entryCount; i++, pos += 12) {
               if (pos + 12 > data.length) break;
               int tag = readU16(data, pos, littleEndian);
               if (tag == 0x0112) {
                    return readU16(data, pos + 8, littleEndian);
               }
          }
          return 1;
     }

     private static int readU16(byte[] data, int offset, boolean littleEndian) {
          if (littleEndian) {
               return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
          }
          return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
     }

     private static long readU32(byte[] data, boolean littleEndian) {
          if (littleEndian) {
               return (data[10] & 0xFFL)
                       | ((data[10 + 1] & 0xFFL) << 8)
                       | ((data[10 + 2] & 0xFFL) << 16)
                       | ((data[10 + 3] & 0xFFL) << 24);
          }
          return ((data[10] & 0xFFL) << 24)
                  | ((data[10 + 1] & 0xFFL) << 16)
                  | ((data[10 + 2] & 0xFFL) << 8)
                  | (data[10 + 3] & 0xFFL);
     }

     public static class TerminalRunner {

          private volatile Process activeFfmpeg = null;

          public void run(Path inputPath, RenderConfig config) throws Exception {
               PrintStream out = new PrintStream(
                       new BufferedOutputStream(System.out, 131072),
                       false,
                       StandardCharsets.UTF_8
               );

               Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    Process p = activeFfmpeg;
                    if (p != null && p.isAlive()) {
                         p.destroyForcibly();
                    }
                    System.out.print("\u001B[0m\u001B[?25h\n");
                    System.out.flush();
               }));

               if (config.demoMode) {
                    runDemoTerminal(out, config);
                    return;
               }

               if (inputPath == null || !Files.exists(inputPath)) {
                    throw new FileNotFoundException("Input file not found: " + inputPath);
               }

               if (isImageFile(inputPath)) {
                    renderImageTerminal(inputPath, out, config);
               } else if (isVideoFile(inputPath)) {
                    renderVideoTerminal(inputPath, out, config);
               } else {
                    BufferedImage testImg = readImage(inputPath);
                    if (testImg != null) {
                         renderBufferedImageTerminal(testImg, out, config);
                    } else {
                         renderVideoTerminal(inputPath, out, config);
                    }
               }
          }

          private void renderImageTerminal(Path imagePath, PrintStream out, RenderConfig config) throws IOException {
               BufferedImage img = readImage(imagePath);
               if (img == null) {
                    throw new IOException("Could not decode image file: " + imagePath);
               }
               renderBufferedImageTerminal(img, out, config);
          }

          private void renderBufferedImageTerminal(BufferedImage img, PrintStream out, RenderConfig config) throws IOException {
               AsciiFrame frame = AsciiConverter.fromBufferedImage(img, config);
               out.println(frame.toAnsiString(config));
               out.flush();

               if (config.outputTxtPath != null) {
                    Files.writeString(Paths.get(config.outputTxtPath), frame.toPlainText(), StandardCharsets.UTF_8);
                    System.err.println("Saved plain ASCII text to: " + config.outputTxtPath);
               }
          }

          private void renderVideoTerminal(Path videoPath, PrintStream out, RenderConfig config) throws Exception {
               if (!FfmpegDecoder.isFfmpegAvailable()) {
                    throw new IllegalStateException(
                            """
                            FFmpeg is required to decode .mp4 video files, but 'ffmpeg' was not found on your PATH.
                            Install FFmpeg:
                              - Windows: winget install Gyan.FFmpeg
                              - macOS:   brew install ffmpeg
                              - Linux:   sudo apt install ffmpeg"""
                    );
               }

               if (config.outputTxtPath != null) {
                    throw new IllegalArgumentException("--out works with images only");
               }

               VideoMetadata meta = FfmpegDecoder.probe(videoPath);
               boolean swapDims = Math.floorMod(config.rotationTurns, 2) == 1;
               int srcW = swapDims ? meta.height() : meta.width();
               int srcH = swapDims ? meta.width() : meta.height();
               int cols = Math.max(16, config.width);
               int rows = AsciiConverter.computeRows(srcW, srcH, cols, config.aspectRatio);
               double targetFps = config.fpsOverride > 0.0 ? config.fpsOverride : meta.fps();
               long frameDurationNs = Math.max(1_000_000L, (long) (1_000_000_000.0 / targetFps));

               out.print("\u001B[2J\u001B[?25l");
               out.flush();

               byte[] frameBuffer = new byte[cols * rows * 3];

               do {
                    Process ffmpeg = FfmpegDecoder.startRawRgbStream(videoPath, cols, rows, targetFps, config.rotationTurns, 0.0);
                    activeFfmpeg = ffmpeg;

                    try (InputStream rawIn = new BufferedInputStream(ffmpeg.getInputStream(), Math.max(65536, frameBuffer.length * 2))) {
                         long playbackStartNs = System.nanoTime();
                         long frameIndex = 0;

                         while (!Thread.currentThread().isInterrupted() && FfmpegDecoder.readFully(rawIn, frameBuffer)) {
                              if (frameIndex == 0) playbackStartNs = System.nanoTime(); // don't drop frame 0
                              long targetTimeNs = playbackStartNs + frameIndex * frameDurationNs;
                              long nowNs = System.nanoTime();

                              if (nowNs - targetTimeNs > (frameDurationNs * 3L) / 2L) {
                                   frameIndex++;
                                   continue;
                              }

                              AsciiFrame frame = AsciiConverter.fromRawRgb(frameBuffer, cols, rows, config, false);

                              long sleepNs = targetTimeNs - System.nanoTime();
                              if (sleepNs > 500_000L) {
                                   LockSupport.parkNanos(sleepNs);
                                   if (Thread.currentThread().isInterrupted()) break;
                              }

                              out.print("\u001B[H");
                              out.print(frame.toAnsiString(config));
                              out.printf(Locale.US, "\n\u001B[90m[%s | %dx%d | %.1f fps | Ctrl+C to quit]\u001B[K\u001B[0m",
                                      videoPath.getFileName(), cols, rows, targetFps);
                              out.flush();
                              frameIndex++;
                         }
                         if (frameIndex == 0 && !Thread.currentThread().isInterrupted()) {
                              throw new IOException("FFmpeg produced no frames: " + videoPath);
                         }
                    } finally {
                         if (ffmpeg.isAlive()) {
                              ffmpeg.destroyForcibly();
                         }
                         activeFfmpeg = null;
                    }
               } while (config.loop && !Thread.currentThread().isInterrupted());

               out.print("\u001B[0m\u001B[?25h\n");
               out.flush();
          }

          private void runDemoTerminal(PrintStream out, RenderConfig config) {
               int cols = Math.max(20, config.width);
               double aspect = Math.floorMod(config.rotationTurns, 2) == 1 ? (16.0 / 9.0) : 0.5625;
               int rows = Math.max(10, (int) Math.round(cols * aspect * config.aspectRatio));
               double fps = config.fpsOverride > 0 ? config.fpsOverride : 30.0;
               long frameNs = (long) (1_000_000_000.0 / fps);

               out.print("\u001B[2J\u001B[?25l");
               out.flush();

               long startNs = System.nanoTime();
               long frameIndex = 0;

               while (!Thread.currentThread().isInterrupted()) {
                    double elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
                    AsciiFrame frame = AsciiConverter.generateDemoFrame(cols, rows, elapsedSec, config);

                    out.print("\u001B[H");
                    out.print(frame.toAnsiString(config));
                    out.printf(Locale.US, "\n\u001B[90m[Procedural Plasma Demo | %dx%d | %.0f fps | Ctrl+C to quit]\u001B[K\u001B[0m",
                            cols, rows, fps);
                    out.flush();

                    frameIndex++;
                    long nextNs = startNs + frameIndex * frameNs;
                    long sleepNs = nextNs - System.nanoTime();
                    if (sleepNs > 500_000L) {
                         LockSupport.parkNanos(sleepNs);
                    }
               }
          }
     }

     public static class AsciiCanvas extends JPanel {

          private static final Color BG_DARK = new Color(13, 15, 20);
          private static final Color BG_LIGHT = new Color(244, 245, 248);
          private static final Color PHOSPHOR_GREEN = new Color(74, 222, 128);
          private static final Color MONO_LIGHT_TEXT = new Color(235, 238, 245);
          private static final Color MONO_DARK_TEXT = new Color(24, 27, 34);

          private volatile AsciiFrame currentFrame;
          private volatile RenderConfig currentConfig;

          public AsciiCanvas(RenderConfig initialConfig) {
               this.currentConfig = initialConfig.copy();
               setBackground(BG_DARK);
               setOpaque(true);
               setDoubleBuffered(true);
          }

          public void setFrame(AsciiFrame frame, RenderConfig config) {
               this.currentFrame = frame;
               this.currentConfig = config.copy();
               repaint();
          }

          public AsciiFrame getCurrentFrame() {
               return currentFrame;
          }

          @Override
          protected void paintComponent(Graphics g) {
               super.paintComponent(g);
               Graphics2D g2 = (Graphics2D) g.create();
               try {
                    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

                    RenderConfig cfg = this.currentConfig;
                    boolean lightBg = cfg.invert && cfg.colorMode != ColorMode.TRUECOLOR;
                    g2.setColor(lightBg ? BG_LIGHT : BG_DARK);
                    g2.fillRect(0, 0, getWidth(), getHeight());

                    AsciiFrame frame = this.currentFrame;
                    if (frame == null) {
                         drawWelcomePlaceholder(g2);
                         return;
                    }

                    int cols = frame.cols();
                    int rows = frame.rows();
                    char[] chars = frame.chars();
                    int[] rgb = frame.rgb();

                    int pad = 16;
                    int availW = Math.max(100, getWidth() - pad * 2);
                    int availH = Math.max(80, getHeight() - pad * 2);

                    Font baseFont = new Font(Font.MONOSPACED, Font.BOLD, 12);
                    FontMetrics baseFm = g2.getFontMetrics(baseFont);
                    double baseCharW = Math.max(1.0, baseFm.charWidth('M'));
                    double baseCharH = Math.max(1.0, baseFm.getHeight());

                    double scaleX = availW / (cols * baseCharW);
                    double scaleY = availH / (rows * baseCharH);
                    float fontSize = (float) Math.clamp(12.0 * Math.min(scaleX, scaleY), 4.0, 36.0);

                    Font drawFont = baseFont.deriveFont(fontSize);
                    g2.setFont(drawFont);
                    FontMetrics fm = g2.getFontMetrics();

                    int charW = Math.max(1, fm.charWidth('M'));
                    int charH = Math.max(1, fm.getHeight());
                    int totalW = charW * cols;
                    int totalH = charH * rows;

                    int startX = (getWidth() - totalW) / 2;
                    int startY = (getHeight() - totalH) / 2 + fm.getAscent();

                    if (cfg.colorMode == ColorMode.TRUECOLOR) {
                         int lastRgb = -1;
                         int idx = 0;
                         for (int r = 0; r < rows; r++) {
                              int y = startY + r * charH;
                              for (int c = 0; c < cols; c++, idx++) {
                                   char ch = chars[idx];
                                   if (ch == ' ') continue;
                                   int rgbVal = rgb[idx];
                                   if (rgbVal != lastRgb) {
                                        g2.setColor(new Color(rgbVal));
                                        lastRgb = rgbVal;
                                   }
                                   g2.drawChars(chars, idx, 1, startX + c * charW, y);
                              }
                         }
                    } else {
                         if (cfg.colorMode == ColorMode.MONO_GREEN) {
                              g2.setColor(PHOSPHOR_GREEN);
                         } else {
                              g2.setColor(lightBg ? MONO_DARK_TEXT : MONO_LIGHT_TEXT);
                         }
                         for (int r = 0; r < rows; r++) {
                              int y = startY + r * charH;
                              g2.drawChars(chars, r * cols, cols, startX, y);
                         }
                    }
               } finally {
                    g2.dispose();
               }
          }

          private void drawWelcomePlaceholder(Graphics2D g2) {
               g2.setColor(new Color(148, 163, 184));
               g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
               String title = "Drop a .JPG or .MP4 file here";
               FontMetrics fm1 = g2.getFontMetrics();
               g2.drawString(title, (getWidth() - fm1.stringWidth(title)) / 2, getHeight() / 2 - 10);

               g2.setColor(new Color(100, 116, 139));
               g2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
               String sub = "Or click 'Open .JPG / .MP4' / 'Run Demo' in the toolbar above";
               FontMetrics fm2 = g2.getFontMetrics();
               g2.drawString(sub, (getWidth() - fm2.stringWidth(sub)) / 2, getHeight() / 2 + 18);
          }
     }

     public static class SwingGuiPlayer extends JFrame {

          private static final Color SURFACE_BG = new Color(22, 26, 35);
          private static final Color BORDER_COLOR = new Color(45, 52, 68);
          private static final Color TEXT_PRIMARY = new Color(226, 232, 240);
          private static final Color TEXT_MUTED = new Color(148, 163, 184);
          private static final Color ACCENT_BLUE = new Color(59, 130, 246);

          private final RenderConfig config;
          private final AsciiCanvas canvas;
          private final JLabel statusLabel;
          private final JButton playPauseBtn;
          private final JButton rotateBtn;
          private final JSlider widthSlider;
          private final JLabel widthValueLabel;
          private final JComboBox<String> charsetCombo;
          private final JComboBox<ColorMode> colorCombo;
          private final JCheckBox invertCheck;
          private final JCheckBox loopCheck;

          private final AtomicInteger playbackGeneration = new AtomicInteger(0);
          private final AtomicBoolean paused = new AtomicBoolean(false);
          private final Object pauseLock = new Object();
          private volatile Process activeFfmpegProcess = null;
          private volatile Path loadedPath = null;
          private volatile BufferedImage loadedImage = null;
          private volatile boolean isRunningDemo = false;
          private double positionSec = 0.0; // position of the frame on screen (EDT only)

          public SwingGuiPlayer(RenderConfig initialConfig, Path initialFile) {
               super("Eva — ASCII Video & Image Renderer");
               this.config = initialConfig.copy();
               this.config.aspectRatio = 0.52;

               setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
               setSize(1120, 740);
               setMinimumSize(new Dimension(780, 520));
               setLocationRelativeTo(null);
               getContentPane().setBackground(SURFACE_BG);
               setLayout(new BorderLayout());

               JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
               topBar.setBackground(SURFACE_BG);
               topBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR));

               JButton openBtn = createStyledButton("Open .JPG / .MP4", ACCENT_BLUE);
               playPauseBtn = createStyledButton("Pause", new Color(51, 65, 85));
               playPauseBtn.setEnabled(false);
               rotateBtn = createStyledButton("Rotate 90°", new Color(51, 65, 85));
               updateRotateButtonText();
               JButton demoBtn = createStyledButton("Run Demo", new Color(16, 122, 87));
               JButton exportBtn = createStyledButton("Export .TXT", new Color(51, 65, 85));

               topBar.add(openBtn);
               topBar.add(playPauseBtn);
               topBar.add(rotateBtn);
               topBar.add(demoBtn);
               topBar.add(exportBtn);
               add(topBar, BorderLayout.NORTH);

               canvas = new AsciiCanvas(config);
               add(canvas, BorderLayout.CENTER);

               JPanel bottomContainer = new JPanel(new BorderLayout());
               bottomContainer.setBackground(SURFACE_BG);
               bottomContainer.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR));

               JPanel controlsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 6));
               controlsPanel.setBackground(SURFACE_BG);

               JLabel wLbl = createLabel("Width:");
               widthSlider = new JSlider(40, 220, Math.clamp(config.width, 40, 220));
               widthSlider.setBackground(SURFACE_BG);
               widthSlider.setPreferredSize(new Dimension(135, 24));
               widthValueLabel = createLabel(widthSlider.getValue() + " cols");
               widthValueLabel.setPreferredSize(new Dimension(56, 20));

               charsetCombo = new JComboBox<>(CHARSETS.keySet().toArray(new String[0]));
               charsetCombo.setSelectedItem(config.charsetName);
               charsetCombo.setFocusable(false);

               colorCombo = new JComboBox<>(ColorMode.values());
               colorCombo.setSelectedItem(config.colorMode);
               colorCombo.setFocusable(false);

               invertCheck = new JCheckBox("Invert", config.invert);
               invertCheck.setBackground(SURFACE_BG);
               invertCheck.setForeground(TEXT_PRIMARY);
               invertCheck.setFocusable(false);

               loopCheck = new JCheckBox("Loop Video", config.loop);
               loopCheck.setBackground(SURFACE_BG);
               loopCheck.setForeground(TEXT_PRIMARY);
               loopCheck.setFocusable(false);

               controlsPanel.add(wLbl);
               controlsPanel.add(widthSlider);
               controlsPanel.add(widthValueLabel);
               controlsPanel.add(createLabel("Ramp:"));
               controlsPanel.add(charsetCombo);
               controlsPanel.add(createLabel("Style:"));
               controlsPanel.add(colorCombo);
               controlsPanel.add(invertCheck);
               controlsPanel.add(loopCheck);

               statusLabel = new JLabel("Ready. FFmpeg for MP4: " +
                       (FfmpegDecoder.isFfmpegAvailable() ? "Detected" : "Not Found (JPG still works natively)"));
               statusLabel.setForeground(TEXT_MUTED);
               statusLabel.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
               statusLabel.setBorder(new EmptyBorder(2, 12, 8, 12));

               bottomContainer.add(controlsPanel, BorderLayout.NORTH);
               bottomContainer.add(statusLabel, BorderLayout.SOUTH);
               add(bottomContainer, BorderLayout.SOUTH);

               openBtn.addActionListener(e -> chooseAndOpenMedia());
               demoBtn.addActionListener(e -> startDemoPlayback(0.0, false));
               exportBtn.addActionListener(e -> exportCurrentFrameToTxt());
               playPauseBtn.addActionListener(e -> togglePause());
               rotateBtn.addActionListener(e -> rotateMedia90());
               widthSlider.addChangeListener(e -> {
                    config.width = widthSlider.getValue();
                    widthValueLabel.setText(config.width + " cols");
                    if (!widthSlider.getValueIsAdjusting()) {
                         reloadCurrentResolution();
                    }
               });

               charsetCombo.addActionListener(e -> {
                    config.charsetName = (String) charsetCombo.getSelectedItem();
                    refreshVisualSettings();
               });

               colorCombo.addActionListener(e -> {
                    config.colorMode = (ColorMode) colorCombo.getSelectedItem();
                    refreshVisualSettings();
               });

               invertCheck.addActionListener(e -> {
                    config.invert = invertCheck.isSelected();
                    refreshVisualSettings();
               });

               loopCheck.addActionListener(e -> config.loop = loopCheck.isSelected());

               setTransferHandler(new TransferHandler() {
                    @Override
                    public boolean canImport(TransferSupport support) {
                         return support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
                    }

                    @Override
                    @SuppressWarnings("unchecked")
                    public boolean importData(TransferSupport support) {
                         try {
                              List<File> files = (List<File>) support.getTransferable()
                                      .getTransferData(DataFlavor.javaFileListFlavor);
                              if (!files.isEmpty()) {
                                   config.rotationTurns = 0;
                                   updateRotateButtonText();
                                   loadMediaFile(files.getFirst().toPath());
                                   return true;
                              }
                         } catch (Exception ex) {
                              setStatus("Drag-and-drop failed: " + ex.getMessage(), true);
                         }
                         return false;
                    }
               });

               addWindowListener(new WindowAdapter() {
                    @Override
                    public void windowClosing(WindowEvent e) {
                         stopPlayback();
                    }
               });

               if (initialConfig.demoMode) {
                    startDemoPlayback(0.0, false);
               } else if (initialFile != null) {
                    loadMediaFile(initialFile);
               }
          }

          private JButton createStyledButton(String text, Color bg) {
               JButton btn = new JButton(text);
               btn.setBackground(bg);
               btn.setForeground(Color.WHITE);
               btn.setFocusPainted(false);
               btn.setBorderPainted(false);
               btn.setOpaque(true);
               btn.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
               btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
               btn.setBorder(new EmptyBorder(7, 14, 7, 14));
               return btn;
          }

          private JLabel createLabel(String text) {
               JLabel lbl = new JLabel(text);
               lbl.setForeground(TEXT_PRIMARY);
               lbl.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
               return lbl;
          }

          private void setStatus(String message, boolean isError) {
               SwingUtilities.invokeLater(() -> {
                    statusLabel.setForeground(isError ? new Color(248, 113, 113) : TEXT_MUTED);
                    statusLabel.setText(message);
               });
          }

          private void chooseAndOpenMedia() {
               JFileChooser chooser = new JFileChooser();
               chooser.setDialogTitle("Select a JPG Image or MP4 Video");
               chooser.setFileFilter(new FileNameExtensionFilter(
                       "Images & Videos (*.jpg, *.jpeg, *.png, *.mp4, *.mov, *.mkv, *.webm)",
                       "jpg", "jpeg", "png", "bmp", "mp4", "m4v", "mov", "mkv", "webm", "avi", "gif"
               ));
               if (loadedPath != null && loadedPath.getParent() != null) {
                    chooser.setCurrentDirectory(loadedPath.getParent().toFile());
               }
               if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                    config.rotationTurns = 0;
                    updateRotateButtonText();
                    loadMediaFile(chooser.getSelectedFile().toPath());
               }
          }

          private void exportCurrentFrameToTxt() {
               AsciiFrame frame = canvas.getCurrentFrame();
               if (frame == null) {
                    setStatus("Nothing rendered yet to export.", true);
                    return;
               }
               JFileChooser chooser = new JFileChooser();
               chooser.setDialogTitle("Export ASCII Art as Text");
               chooser.setSelectedFile(new File("ascii_output.txt"));
               if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
                    try {
                         Path out = chooser.getSelectedFile().toPath();
                         Files.writeString(out, frame.toPlainText(), StandardCharsets.UTF_8);
                         setStatus("Exported ASCII text to " + out.toAbsolutePath(), false);
                    } catch (IOException ex) {
                         setStatus("Export failed: " + ex.getMessage(), true);
                    }
               }
          }

          private void togglePause() {
               boolean nowPaused = !paused.get();
               paused.set(nowPaused);
               if (!nowPaused) {
                    synchronized (pauseLock) {
                         pauseLock.notifyAll();
                    }
               }
               playPauseBtn.setText(nowPaused ? "Resume" : "Pause");
          }

          private void rotateMedia90() {
               config.rotationTurns = (config.rotationTurns + 1) % 4;
               updateRotateButtonText();
               reloadCurrentResolution();
          }

          private void updateRotateButtonText() {
               int deg = Math.floorMod(config.rotationTurns, 4) * 90;
               rotateBtn.setText(deg == 0 ? "Rotate 90°" : "Rotate (" + deg + "°)");
          }

          private void stopPlayback() {
               playbackGeneration.incrementAndGet();
               paused.set(false);
               synchronized (pauseLock) {
                    pauseLock.notifyAll();
               }
               Process p = activeFfmpegProcess;
               if (p != null && p.isAlive()) {
                    p.destroyForcibly();
               }
               activeFfmpegProcess = null;
               SwingUtilities.invokeLater(() -> {
                    playPauseBtn.setText("Pause");
                    playPauseBtn.setEnabled(false);
               });
          }

          private void refreshVisualSettings() {
               if (loadedImage != null && loadedImage.getColorModel().hasAlpha()) {
                    AsciiFrame frame = AsciiConverter.fromBufferedImage(loadedImage, config);
                    canvas.setFrame(frame, config);
                    return;
               }
               AsciiFrame cur = canvas.getCurrentFrame();
               if (cur != null) {
                    AsciiFrame remapped = AsciiConverter.remapFrame(cur, config);
                    canvas.setFrame(remapped, config);
               }
          }

          private void reloadCurrentResolution() {
               if (loadedImage != null) {
                    AsciiFrame frame = AsciiConverter.fromBufferedImage(loadedImage, config);
                    canvas.setFrame(frame, config);
                    String name = loadedPath != null ? loadedPath.getFileName().toString() : "image";
                    setStatus(String.format("Image: %s | Grid: %dx%d",
                            name, frame.cols(), frame.rows()), false);
               } else if (isRunningDemo) {
                    startDemoPlayback(positionSec, paused.get());
               } else if (loadedPath != null && !isImageFile(loadedPath)) {
                    startVideoPlayback(loadedPath, positionSec, paused.get());
               }
          }

          public void loadMediaFile(Path path) {
               stopPlayback();
               if (!Files.exists(path)) {
                    setStatus("File does not exist: " + path, true);
                    return;
               }
               this.loadedPath = path;
               this.loadedImage = null;
               this.isRunningDemo = false;
               this.positionSec = 0.0;

               if (isImageFile(path)) {
                    loadImageAsync(path);
               } else if (isVideoFile(path)) {
                    startVideoPlayback(path, 0.0, false);
               } else {
                    try {
                         BufferedImage img = readImage(path);
                         if (img != null) {
                              this.loadedImage = img;
                              AsciiFrame frame = AsciiConverter.fromBufferedImage(img, config);
                              canvas.setFrame(frame, config);
                              setStatus(String.format("Image: %s (%dx%d px) -> Grid: %dx%d",
                                      path.getFileName(), img.getWidth(), img.getHeight(), frame.cols(), frame.rows()), false);
                              return;
                         }
                    } catch (IOException ignored) {
                    }
                    startVideoPlayback(path, 0.0, false);
               }
          }

          private void loadImageAsync(Path path) {
               setStatus("Loading image " + path.getFileName() + "...", false);
               final int gen = playbackGeneration.get();
               Thread t = new Thread(() -> {
                    try {
                         BufferedImage img = readImage(path);
                         if (img == null) {
                              if (playbackGeneration.get() == gen) {
                                   setStatus("Unsupported or corrupt image file: " + path.getFileName(), true);
                              }
                              return;
                         }
                         AsciiFrame frame = AsciiConverter.fromBufferedImage(img, config);
                         SwingUtilities.invokeLater(() -> {
                              if (playbackGeneration.get() != gen) return;
                              loadedImage = img;
                              canvas.setFrame(frame, config);
                              setStatus(String.format("Image: %s (%dx%d px) -> ASCII Grid: %dx%d",
                                      path.getFileName(), img.getWidth(), img.getHeight(), frame.cols(), frame.rows()), false);
                         });
                    } catch (Exception ex) {
                         if (playbackGeneration.get() == gen) {
                              setStatus("Error reading image: " + ex.getMessage(), true);
                         }
                    }
               }, "ascii-image-loader");
               t.setDaemon(true);
               t.start();
          }

          private void startVideoPlayback(Path videoPath, double fromSec, boolean startPaused) {
               stopPlayback();
               if (!FfmpegDecoder.isFfmpegAvailable()) {
                    setStatus("FFmpeg is not installed or not on PATH. Install FFmpeg to play .mp4 videos.", true);
                    return;
               }

               final int gen = playbackGeneration.incrementAndGet();
               this.loadedPath = videoPath;
               this.loadedImage = null;
               this.isRunningDemo = false;
               paused.set(startPaused);

               SwingUtilities.invokeLater(() -> {
                    playPauseBtn.setText(startPaused ? "Resume" : "Pause");
                    playPauseBtn.setEnabled(true);
               });

               Thread playerThread = new Thread(() -> {
                    try {
                         setStatus("Probing video " + videoPath.getFileName() + "...", false);
                         VideoMetadata meta = FfmpegDecoder.probe(videoPath);
                         boolean swapDims = Math.floorMod(config.rotationTurns, 2) == 1;
                         int srcW = swapDims ? meta.height() : meta.width();
                         int srcH = swapDims ? meta.width() : meta.height();
                         int cols = Math.max(16, config.width);
                         int rows = AsciiConverter.computeRows(srcW, srcH, cols, config.aspectRatio);
                         double targetFps = config.fpsOverride > 0 ? config.fpsOverride : meta.fps();
                         long frameDurationNs = Math.max(1_000_000L, (long) (1_000_000_000.0 / targetFps));
                         byte[] rawBuf = new byte[cols * rows * 3];

                         double offsetSec = fromSec;

                         do {
                              if (playbackGeneration.get() != gen) break;
                              final double passStartSec = offsetSec;
                              offsetSec = 0.0; // later loop passes start at the beginning

                              Process ffmpeg = FfmpegDecoder.startRawRgbStream(videoPath, cols, rows, targetFps, config.rotationTurns,
                                      Math.max(0.0, passStartSec - 0.5 / targetFps));
                              activeFfmpegProcess = ffmpeg;

                              try (InputStream rawIn = new BufferedInputStream(
                                      ffmpeg.getInputStream(), Math.max(65536, rawBuf.length * 2))) {

                                   long startNs = System.nanoTime();
                                   long frameIdx = 0;

                                   while (playbackGeneration.get() == gen && FfmpegDecoder.readFully(rawIn, rawBuf)) {
                                        // start the clock when FFmpeg delivers, so frame 0 is never dropped
                                        if (frameIdx == 0) startNs = System.nanoTime();

                                        // always draw the first frame, even when starting paused
                                        if (paused.get() && frameIdx > 0) {
                                             long pauseStart = System.nanoTime();
                                             synchronized (pauseLock) {
                                                  while (paused.get() && playbackGeneration.get() == gen) {
                                                       pauseLock.wait();
                                                  }
                                             }
                                             startNs += (System.nanoTime() - pauseStart);
                                             if (playbackGeneration.get() != gen) break;
                                        }

                                        long targetNs = startNs + frameIdx * frameDurationNs;
                                        long nowNs = System.nanoTime();

                                        if (nowNs - targetNs > (frameDurationNs * 3L) / 2L) {
                                             frameIdx++;
                                             continue;
                                        }

                                        AsciiFrame frame = AsciiConverter.fromRawRgb(rawBuf, cols, rows, config, true);

                                        long sleepNs = targetNs - System.nanoTime();
                                        if (sleepNs > 500_000L) {
                                             LockSupport.parkNanos(sleepNs);
                                             if (Thread.currentThread().isInterrupted() || playbackGeneration.get() != gen) break;
                                        }

                                        final double frameSec = passStartSec + frameIdx / targetFps;
                                        SwingUtilities.invokeLater(() -> {
                                             if (playbackGeneration.get() != gen) return;
                                             canvas.setFrame(frame, config);
                                             positionSec = frameSec;
                                        });

                                        if (frameIdx % 10 == 0) {
                                             setStatus(String.format(Locale.US,
                                                     "Playing: %s | Source: %dx%d | Grid: %dx%d | %.1f fps | Frame %d",
                                                     videoPath.getFileName(), srcW, srcH,
                                                     cols, rows, targetFps, Math.round(frameSec * targetFps)), false);
                                        }
                                        frameIdx++;
                                   }
                                   if (frameIdx == 0 && playbackGeneration.get() == gen) {
                                        throw new IOException("FFmpeg produced no frames: " + videoPath);
                                   }
                              } finally {
                                   if (ffmpeg.isAlive()) {
                                        ffmpeg.destroyForcibly();
                                   }
                                   if (activeFfmpegProcess == ffmpeg) {
                                        activeFfmpegProcess = null;
                                   }
                              }
                         } while (config.loop && playbackGeneration.get() == gen);

                         if (playbackGeneration.get() == gen) {
                              setStatus("Finished playing " + videoPath.getFileName() + " (enable 'Loop Video' to repeat)", false);
                              SwingUtilities.invokeLater(() -> playPauseBtn.setEnabled(false));
                         }
                    } catch (InterruptedException ignored) {
                         Thread.currentThread().interrupt();
                    } catch (Exception ex) {
                         if (playbackGeneration.get() == gen) {
                              setStatus("Video playback error: " + ex.getMessage(), true);
                         }
                    }
               }, "ascii-video-player");
               playerThread.setDaemon(true);
               playerThread.start();
          }

          private void startDemoPlayback(double fromSec, boolean startPaused) {
               stopPlayback();
               final int gen = playbackGeneration.incrementAndGet();
               this.loadedPath = null;
               this.loadedImage = null;
               this.isRunningDemo = true;
               this.positionSec = fromSec;
               paused.set(startPaused);

               SwingUtilities.invokeLater(() -> {
                    playPauseBtn.setText(startPaused ? "Resume" : "Pause");
                    playPauseBtn.setEnabled(true);
               });

               Thread demoThread = new Thread(() -> {
                    int cols = Math.max(24, config.width);
                    double aspect = Math.floorMod(config.rotationTurns, 2) == 1 ? (16.0 / 9.0) : 0.5625;
                    int rows = Math.max(12, (int) Math.round(cols * aspect * config.aspectRatio));
                    long frameNs = 33_333_333L;
                    long startNs = System.nanoTime();
                    long frameIdx = 0;

                    setStatus(String.format("Running Procedural Plasma Demo | Grid: %dx%d | 30.0 fps", cols, rows), false);

                    try {
                         while (playbackGeneration.get() == gen) {
                              if (paused.get() && frameIdx > 0) {
                                   long pauseStart = System.nanoTime();
                                   synchronized (pauseLock) {
                                        while (paused.get() && playbackGeneration.get() == gen) {
                                             pauseLock.wait();
                                        }
                                   }
                                   startNs += (System.nanoTime() - pauseStart);
                                   continue;
                              }

                              if (frameIdx == 0) startNs = System.nanoTime();
                              double elapsedSec = frameIdx == 0 ? fromSec
                                      : fromSec + (System.nanoTime() - startNs) / 1_000_000_000.0;
                              AsciiFrame frame = AsciiConverter.generateDemoFrame(cols, rows, elapsedSec, config);
                              SwingUtilities.invokeLater(() -> {
                                   if (playbackGeneration.get() != gen) return;
                                   canvas.setFrame(frame, config);
                                   positionSec = elapsedSec;
                              });

                              frameIdx++;
                              long nextNs = startNs + frameIdx * frameNs;
                              long sleepNs = nextNs - System.nanoTime();
                              if (sleepNs > 500_000L) {
                                   LockSupport.parkNanos(sleepNs);
                                   if (Thread.currentThread().isInterrupted()) break;
                              }
                         }
                    } catch (InterruptedException ignored) {
                         Thread.currentThread().interrupt();
                    }
               }, "ascii-demo-player");
               demoThread.setDaemon(true);
               demoThread.start();
          }
     }

     public static void printUsage() {
          System.out.println("Eva — ASCII Video & Image Renderer (supports .jpg/.png and .mp4/.mov/.mkv)");
          System.out.println();
          System.out.println("Usage:");
          System.out.println("  java Eva                         Launch interactive Swing GUI");
          System.out.println("  java Eva <file.jpg|file.mp4>     Render media directly in terminal");
          System.out.println("  java Eva <file> [options]");
          System.out.println();
          System.out.println("Options:");
          System.out.println("  --width <N>        Output width in characters (default: 100)");
          System.out.println("  --fps <N>          Override video playback framerate (default: source FPS)");
          System.out.println("  --color            24-bit ANSI TrueColor output (default)");
          System.out.println("  --mono             Monochrome white output");
          System.out.println("  --green            Retro phosphor-green output");
          System.out.println("  --charset <name>   Ramp: standard, detailed, blocks, minimal");
          System.out.println("  --invert           Invert luminance (useful for light terminal backgrounds)");
          System.out.println("  --loop             Loop video playback continuously");
          System.out.println("  --rotate <deg>     Rotate output clockwise (0, 90, 180, 270)");
          System.out.println("  --out <file.txt>   Save plain ASCII output to a text file (for images)");
          System.out.println("  --gui              Open media inside the interactive Swing GUI player");
          System.out.println("  --demo             Run built-in animated procedural ASCII plasma demo");
          System.out.println("  --help, -h         Show this help message");
     }

     public static void main(String[] args) {
          RenderConfig config = new RenderConfig();
          Path inputPath = null;

          if (args.length == 0) {
               if (!GraphicsEnvironment.isHeadless()) {
                    launchGui(config, null);
               } else {
                    printUsage();
               }
               return;
          }

          try {
               for (int i = 0; i < args.length; i++) {
                    String arg = args[i];
                    switch (arg) {
                         case "--help", "-h" -> {
                              printUsage();
                              return;
                         }
                         case "--width", "-w" -> {
                              if (i + 1 >= args.length) throw new IllegalArgumentException("--width requires a number");
                              config.width = Math.max(16, Integer.parseInt(args[++i]));
                         }
                         case "--fps" -> {
                              if (i + 1 >= args.length) throw new IllegalArgumentException("--fps requires a number");
                              config.fpsOverride = Double.parseDouble(args[++i]);
                         }
                         case "--color" -> config.colorMode = ColorMode.TRUECOLOR;
                         case "--mono", "--no-color" -> config.colorMode = ColorMode.MONO_WHITE;
                         case "--green" -> config.colorMode = ColorMode.MONO_GREEN;
                         case "--charset", "-c" -> {
                              if (i + 1 >= args.length) throw new IllegalArgumentException("--charset requires a name");
                              String cs = args[++i].toLowerCase(Locale.ROOT);
                              if (!CHARSETS.containsKey(cs)) {
                                   throw new IllegalArgumentException("Unknown charset '" + cs + "'. Choose: " + CHARSETS.keySet());
                              }
                              config.charsetName = cs;
                         }
                         case "--invert" -> config.invert = true;
                         case "--loop" -> config.loop = true;
                         case "--rotate", "-r" -> {
                              if (i + 1 >= args.length) throw new IllegalArgumentException("--rotate requires 0, 90, 180, or 270");
                              int deg = Integer.parseInt(args[++i]);
                              if (deg % 90 != 0) throw new IllegalArgumentException("--rotate must be a multiple of 90");
                              config.rotationTurns = Math.floorMod(deg / 90, 4);
                         }
                         case "--out", "-o" -> {
                              if (i + 1 >= args.length) throw new IllegalArgumentException("--out requires a filepath");
                              config.outputTxtPath = args[++i];
                         }
                         case "--gui" -> config.guiMode = true;
                         case "--demo" -> config.demoMode = true;
                         default -> {
                              if (arg.startsWith("-")) {
                                   throw new IllegalArgumentException("Unknown option: " + arg);
                              }
                              inputPath = Paths.get(arg);
                         }
                    }
               }
          } catch (Exception ex) {
               System.err.println("Argument error: " + ex.getMessage());
               System.err.println("Run with --help for usage instructions.");
               System.exit(1);
          }

          if (config.guiMode) {
               if (GraphicsEnvironment.isHeadless()) {
                    System.err.println("Cannot start --gui in a headless environment.");
                    System.exit(1);
               }
               launchGui(config, inputPath);
               return;
          }

          if (!config.demoMode && inputPath == null) {
               System.err.println("Error: Please specify a .jpg or .mp4 file path, or use --demo / --gui.");
               System.exit(1);
          }

          try {
               new TerminalRunner().run(inputPath, config);
          } catch (Exception ex) {
               System.err.println("Error: " + ex.getMessage());
               System.exit(1);
          }
     }

     private static void launchGui(RenderConfig config, Path initialFile) {
          SwingUtilities.invokeLater(() -> {
               try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
               } catch (Exception ignored) {
               }
               SwingGuiPlayer window = new SwingGuiPlayer(config, initialFile);
               window.setVisible(true);
          });
     }
}