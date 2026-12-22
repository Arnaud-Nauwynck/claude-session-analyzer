package ccsa.core.parse;

import ccsa.core.model.Entry;
import ccsa.core.model.EntryParser;
import ccsa.core.model.SourcePos;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Streams one Claude Code session JSONL file into typed {@link Entry} values.
 *
 * <p>The file is read through a fixed buffer and never loaded whole, so memory use is bounded by
 * the buffer plus the longest single line.
 *
 * <ul>
 *   <li>A line ended by {@code \n} is complete; a trailing {@code \r} is not part of the line.
 *   <li>A final line with no terminator is incomplete: it is not parsed, and {@link
 *       ParseResult#lastCompleteOffset()} stops before it so an incremental re-run reads it again.
 *   <li>A complete line that is not one JSON object is skipped and reported in {@link
 *       ParseResult#skipped()}; it never throws. Whitespace-only lines are ignored silently.
 * </ul>
 */
public final class SessionFileParser {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int BUFFER_SIZE = 64 * 1024;

  private SessionFileParser() {}

  /** Parses the whole file. Line numbers start at 1. */
  public static ParseResult parse(Path file, Consumer<Entry> sink) throws IOException {
    return parse(file, 0, 1, sink);
  }

  /**
   * Parses from {@code startOffset}, which for an incremental run is the {@code lastCompleteOffset}
   * of an earlier run. Line numbers are relative to that offset: use {@link #parse(Path, long,
   * long, Consumer)} to supply the true line number of the line at {@code startOffset}.
   */
  public static ParseResult parse(Path file, long startOffset, Consumer<Entry> sink)
      throws IOException {
    return parse(file, startOffset, 1, sink);
  }

  /**
   * Parses from {@code startOffset}. The offset must be 0 or lie just after a line terminator. If
   * it does not (or is past the end of the file), the file is parsed again from offset 0 and the
   * result carries a {@link ParseResult#warning()}.
   *
   * @param startLineNo the line number of the line at {@code startOffset}; 1 for a full parse
   */
  public static ParseResult parse(
      Path file, long startOffset, long startLineNo, Consumer<Entry> sink) throws IOException {
    Objects.requireNonNull(file, "file");
    Objects.requireNonNull(sink, "sink");
    if (startOffset < 0) {
      throw new IllegalArgumentException("startOffset < 0: " + startOffset);
    }
    try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
      Source src = ch::read;
      if (startOffset == 0) {
        return new Scan(file, src, 0, 1, sink, null).run();
      }
      if (startOffset <= ch.size() && precededByNewline(ch, startOffset)) {
        return new Scan(file, src, startOffset, startLineNo, sink, null).run();
      }
      String warning =
          "startOffset "
              + startOffset
              + " is not just after a line terminator in "
              + file
              + "; re-parsed from offset 0";
      return new Scan(file, src, 0, 1, sink, warning).run();
    }
  }

  /**
   * Parses a whole session file given as a sequential stream, for example a decompressed archive
   * copy. Positions and offsets are those of the decompressed bytes; {@code logicalPath} is only
   * recorded in each {@link SourcePos}, so it should be the path the file is indexed under.
   *
   * @param logicalPath the path the entries are attributed to
   * @param in the file content from its first byte; closed by the caller
   */
  public static ParseResult parse(Path logicalPath, InputStream in, Consumer<Entry> sink)
      throws IOException {
    Objects.requireNonNull(logicalPath, "logicalPath");
    Objects.requireNonNull(in, "in");
    Objects.requireNonNull(sink, "sink");
    ReadableByteChannel rc = Channels.newChannel(in);
    long[] streamPos = {0};
    Source src =
        (dst, pos) -> {
          if (pos != streamPos[0]) {
            throw new IllegalStateException("stream read out of order at " + pos);
          }
          int n = rc.read(dst);
          if (n > 0) {
            streamPos[0] += n;
          }
          return n;
        };
    return new Scan(logicalPath, src, 0, 1, sink, null).run();
  }

  /** Reads bytes at a file offset. */
  private interface Source {
    int read(ByteBuffer dst, long position) throws IOException;
  }

  private static boolean precededByNewline(FileChannel ch, long offset) throws IOException {
    ByteBuffer one = ByteBuffer.allocate(1);
    if (ch.read(one, offset - 1) != 1) {
      return false;
    }
    return one.get(0) == '\n';
  }

  /** Decodes one line, or throws {@link LineRejected} with the reason it is not an entry. */
  private static Entry decode(byte[] bytes, int len, SourcePos pos) throws LineRejected {
    JsonNode node;
    try (JsonParser p = MAPPER.getFactory().createParser(bytes, 0, len)) {
      node = MAPPER.readTree(p);
      if (node == null || p.nextToken() != null) {
        throw new LineRejected("not exactly one JSON value");
      }
    } catch (IOException e) {
      throw new LineRejected("malformed JSON: " + e.getMessage());
    }
    if (!(node instanceof ObjectNode obj)) {
      throw new LineRejected("not a JSON object");
    }
    try {
      return EntryParser.parse(obj, pos);
    } catch (RuntimeException e) {
      throw new LineRejected("mapping failed: " + e);
    }
  }

  private static boolean isBlank(byte[] bytes, int len) {
    for (int i = 0; i < len; i++) {
      if (bytes[i] != ' ' && bytes[i] != '\t') {
        return false;
      }
    }
    return true;
  }

  private static final class LineRejected extends Exception {
    private static final long serialVersionUID = 1L;

    LineRejected(String reason) {
      super(reason, null, false, false);
    }
  }

  /** Byte accumulator for one line; exposes its backing array to avoid a copy per line. */
  private static final class LineBuffer extends ByteArrayOutputStream {
    byte[] array() {
      return buf;
    }
  }

  /** State of one pass over the file. */
  private static final class Scan {
    private final Path file;
    private final Source ch;
    private final Consumer<Entry> sink;
    private final String warning;
    private final ByteBuffer buf = ByteBuffer.allocate(BUFFER_SIZE);
    private final LineBuffer line = new LineBuffer();
    private final List<ParseResult.SkippedLine> skipped = new ArrayList<>();
    private long lineNo;
    private long lineStart;

    /** File offset of {@code buf} index 0 for the current chunk. */
    private long bufBaseOffset;

    private long lastComplete;
    private long entries;

    Scan(
        Path file,
        Source ch,
        long startOffset,
        long startLineNo,
        Consumer<Entry> sink,
        String warning) {
      this.file = file;
      this.ch = ch;
      this.sink = sink;
      this.warning = warning;
      this.lineNo = startLineNo;
      this.lineStart = startOffset;
      this.lastComplete = startOffset;
    }

    ParseResult run() throws IOException {
      long readPos = lineStart;
      buf.limit(0);
      while (true) {
        if (!buf.hasRemaining()) {
          buf.clear();
          bufBaseOffset = readPos;
          int n = ch.read(buf, readPos);
          if (n <= 0) {
            break; // end of file; a partial final line is left unconsumed
          }
          buf.flip();
          readPos += n;
        }
        byte[] arr = buf.array();
        int start = buf.position();
        int end = buf.limit();
        int nl = indexOfNewline(arr, start, end);
        if (nl < 0) {
          line.write(arr, start, end - start);
          buf.position(end);
          continue;
        }
        line.write(arr, start, nl - start);
        buf.position(nl + 1);
        long terminatorOffset = bufBaseOffset + nl;
        onLine(lineStart, line.size());
        lastComplete = terminatorOffset + 1;
        lineStart = lastComplete;
        lineNo++;
        line.reset();
      }
      return new ParseResult(entries, lastComplete, lineNo, List.copyOf(skipped), warning);
    }

    private static int indexOfNewline(byte[] arr, int from, int to) {
      for (int i = from; i < to; i++) {
        if (arr[i] == '\n') {
          return i;
        }
      }
      return -1;
    }

    private void onLine(long offset, int len) {
      byte[] arr = line.array();
      int n = len;
      if (n > 0 && arr[n - 1] == '\r') {
        n--;
      }
      if (isBlank(arr, n)) {
        return;
      }
      SourcePos pos = new SourcePos(file, lineNo, offset, n);
      Entry e;
      try {
        e = decode(arr, n, pos);
      } catch (LineRejected r) {
        skipped.add(new ParseResult.SkippedLine(lineNo, offset, r.getMessage()));
        return;
      }
      entries++;
      sink.accept(e);
    }
  }
}
