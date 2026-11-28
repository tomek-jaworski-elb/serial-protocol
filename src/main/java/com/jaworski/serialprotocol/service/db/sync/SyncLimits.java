package com.jaworski.serialprotocol.service.db.sync;

/**
 * What a sync file may demand of this computer. A ZIP header's sizes are the sender's claim,
 * so every cap is enforced on the bytes actually inflated ({@link SyncByteBudget}); the
 * defaults are far above a real database (photos are at most 10 MB) and exist to stop a
 * crafted file from exhausting memory or disk. Tests pass lower values.
 *
 * @param tableBytes     inflated bytes of manifest.json and every table entry together (rows are held in memory)
 * @param entries        entries in the archive
 * @param rows           rows over all tables
 * @param lineBytes      one row (one line of a table entry); a longer line is refused while it is read, before it is a String
 * @param blobBytes      one photo or thumbnail
 * @param blobTotalBytes all photos and thumbnails loaded by one import or restore
 */
record SyncLimits(long tableBytes, int entries, long rows, int lineBytes, long blobBytes, long blobTotalBytes) {

  static final long MB = 1024 * 1024;

  /*
   * Sized for the container's -Xmx512m (docker-compose.yml), about 150 MB of which the application itself
   * keeps. SyncRow holds a row as a LinkedHashMap of boxed values, which costs roughly 10 times its JSON
   * (measured on the golden rows: about 1-3 KB of heap per row), and an import holds the file's rows once
   * plus two reads of the local tables. So the file's rows may take 16 MB of JSON = at most about 160 MB of
   * heap, 50 000 rows at 3 KB = 150 MB, and a photo is read whole (10 MB at most through the upload form)
   * with a byte[] copy in JDBC: 16 MB. A real database is a few thousand rows, well inside all of it.
   * The photo total stays under sync.max-file-size (2 GB), and the export also counts the file itself
   * against that property, so no file is written that the import would refuse.
   * shortcut: fixed constants, not derived from the heap; if the container's heap shrinks or real data
   * outgrows 16 MB of JSON, change them here and in SyncReaderLimitsTest.
   */
  static final SyncLimits DEFAULT = new SyncLimits(16 * MB, 50_000, 50_000, 256 * 1024, 16 * MB, 1536 * MB);
}
