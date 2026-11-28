package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.configuration.SyncProperties;
import com.jaworski.serialprotocol.service.WebSocketPublisher;
import com.jaworski.serialprotocol.service.db.sync.SyncBackupService;
import com.jaworski.serialprotocol.service.db.sync.SyncBusyException;
import com.jaworski.serialprotocol.service.db.sync.SyncExporter;
import com.jaworski.serialprotocol.service.db.sync.SyncFileNames;
import com.jaworski.serialprotocol.service.db.sync.SyncImportPreview;
import com.jaworski.serialprotocol.service.db.sync.SyncImportResult;
import com.jaworski.serialprotocol.service.db.sync.SyncImportService;
import com.jaworski.serialprotocol.service.db.sync.SyncNodeService;
import com.jaworski.serialprotocol.service.db.sync.SyncRefusedException;
import com.jaworski.serialprotocol.service.db.sync.SyncStaging;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.RequestContextUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.Principal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The synchronisation page (docs/sync-spec.md): node status, export, backups, and the import
 * in two steps (upload and report, then apply). Open to every logged-in user; the admin-only actions (restore, new node id) live
 * under {@code /admin/sync}.
 */
@Controller
@RequestMapping("/sync")
public class SyncController {

  private static final Logger LOG = LoggerFactory.getLogger(SyncController.class);
  private static final String FILE_NAME_HEADER = "X-Sync-File-Name";
  /** What the user sees for a disk or I/O fault; the detail (paths, OS text) goes to the log only. */
  static final String FAULT_MESSAGE = "The server could not read or write the file; see the server log.";

  private final SyncNodeService nodeService;
  private final SyncProperties properties;
  private final WebSocketPublisher webSocketPublisher;
  private final SyncExporter exporter;
  private final SyncBackupService backups;
  private final SyncImportService imports;
  private final Clock clock;

  public SyncController(SyncNodeService nodeService, SyncProperties properties,
      WebSocketPublisher webSocketPublisher, SyncExporter exporter, SyncBackupService backups,
      SyncImportService imports, Clock clock) {
    this.nodeService = nodeService;
    this.properties = properties;
    this.webSocketPublisher = webSocketPublisher;
    this.exporter = exporter;
    this.backups = backups;
    this.imports = imports;
    this.clock = clock;
  }

  @GetMapping
  public String status(Model model) throws IOException {
    model.addAttribute("name", "sync");
    model.addAttribute("node", nodeService.current());
    model.addAttribute("syncMode", properties.getMode());
    model.addAttribute("backupDir", backups.directory().toString());
    model.addAttribute("backupKeep", properties.getBackupKeep());
    model.addAttribute("backups", backups.list());
    model.addAttribute("sessions", webSocketPublisher.liveMapViewerCount());
    model.addAttribute("maxFileSize", properties.getMaxFileSize().toMegabytes() + " MB");
    return "sync";
  }

  /**
   * Step one of the import: the request body is the file itself ({@code application/octet-stream},
   * the name in {@code X-Sync-File-Name}), copied to the work directory and counted against
   * {@code sync.max-file-size}. Not multipart: the container's multipart limit is global
   * (10 MB for photos) and Spring Security would parse a multipart body before the user is
   * known. The page's script sends the CSRF token as a header and then opens the report at the
   * returned location, which reads and analyses the file once.
   */
  @PostMapping(value = "/import", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  public ResponseEntity<Map<String, String>> upload(HttpServletRequest request, Principal principal,
      @RequestHeader(value = FILE_NAME_HEADER, required = false) String encodedName) {
    long max = properties.getMaxFileSize().toBytes();
    if (request.getContentLengthLong() > max) {
      return uploadRefused(HttpStatus.CONTENT_TOO_LARGE,
          "The sync file is larger than the allowed " + properties.getMaxFileSize().toMegabytes() + " MB.");
    }
    String name;
    try {
      name = encodedName == null ? null : URLDecoder.decode(encodedName, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return uploadRefused(HttpStatus.BAD_REQUEST, "The file name could not be read.");
    }
    try {
      SyncStaging.Staged staged = imports.staging().stage(request.getInputStream(), name, principal.getName());
      if (Files.size(staged.file()) == 0) {
        imports.staging().discard(staged.token());
        return uploadRefused(HttpStatus.BAD_REQUEST, "Choose a sync file first.");
      }
      return ResponseEntity.ok(Map.of("location", request.getContextPath() + "/sync/import/" + staged.token()));
    } catch (SyncRefusedException e) {
      return uploadRefused(HttpStatus.CONTENT_TOO_LARGE, e.getMessage());
    } catch (IOException | UncheckedIOException e) {
      LOG.warn("A sync upload could not be stored", e);
      return uploadRefused(HttpStatus.INTERNAL_SERVER_ERROR, FAULT_MESSAGE);
    }
  }

  private static ResponseEntity<Map<String, String>> uploadRefused(HttpStatus status, String message) {
    return ResponseEntity.status(status).body(Map.of("error", message));
  }

  /**
   * The report for a staged file; analysed again on every view, so a refresh shows the current
   * state. A refusal discards the upload and tells the user why, so a file that can never be
   * imported does not wait for the work-dir purge; a server fault (a database hiccup, a bug)
   * keeps it, so a refresh can succeed without uploading again.
   */
  @GetMapping("/import/{token}")
  public String report(@PathVariable String token, Principal principal, Model model,
      RedirectAttributes redirectAttributes) {
    SyncStaging.Staged staged = imports.staging().find(token, principal.getName()).orElse(null);
    if (staged == null) {
      redirectAttributes.addFlashAttribute("errorMessage",
          "The uploaded file is no longer available; upload it again.");
      return "redirect:/sync";
    }
    SyncImportPreview preview;
    try {
      preview = imports.analyze(staged);
    } catch (SyncBusyException e) { // says nothing about the file, which stays for another try
      redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
      return "redirect:/sync";
    } catch (SyncRefusedException e) {
      imports.staging().discard(token);
      LOG.info("Sync file {} refused: {}", staged.originalName(), e.getMessage());
      redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
      return "redirect:/sync";
    } catch (UncheckedIOException e) {
      LOG.warn("Sync file {} could not be read", staged.originalName(), e);
      redirectAttributes.addFlashAttribute("errorMessage", FAULT_MESSAGE);
      return "redirect:/sync";
    }
    model.addAttribute("name", "sync");
    model.addAttribute("preview", preview);
    model.addAttribute("analysis", preview.analysis());
    model.addAttribute("collisionsByTable", preview.analysis().collisionsByTable());
    model.addAttribute("node", nodeService.current());
    return "sync-report";
  }

  /**
   * Step two: every form field except the CSRF token is a collision id with the chosen
   * resolution. A refusal (a decision missing, the database changed since the report) sends
   * the browser back to the report, which is analysed afresh.
   */
  @PostMapping("/import/{token}/apply")
  public String apply(@PathVariable String token, Principal principal, @RequestParam Map<String, String> form,
      RedirectAttributes redirectAttributes) {
    SyncStaging.Staged staged = imports.staging().find(token, principal.getName()).orElse(null);
    if (staged == null) {
      redirectAttributes.addFlashAttribute("errorMessage",
          "The uploaded file is no longer available; upload it again.");
      return "redirect:/sync";
    }
    Map<String, String> resolutions = new LinkedHashMap<>(form);
    resolutions.remove("_csrf");
    SyncImportResult result;
    try {
      result = imports.apply(staged, resolutions);
    } catch (SyncRefusedException e) {
      LOG.info("Sync file {} not applied: {}", staged.originalName(), e.getMessage());
      redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
      return "redirect:/sync/import/" + token;
    } catch (IOException | UncheckedIOException e) {
      LOG.warn("Sync file {} could not be applied", staged.originalName(), e);
      redirectAttributes.addFlashAttribute("errorMessage", FAULT_MESSAGE);
      return "redirect:/sync";
    }
    var report = result.report();
    StringBuilder message = new StringBuilder("Imported " + report.file() + ": " + report.inserted()
        + " record(s) added, " + report.updated() + " updated");
    if (!report.collisions().isEmpty()) {
      message.append(", ").append(report.collisions().size()).append(" collision(s) resolved");
    }
    message.append(". Backup: ").append(result.backup().getFileName()).append('.');
    redirectAttributes.addFlashAttribute("successMessage", message.toString());
    return "redirect:/sync";
  }

  @PostMapping("/import/{token}/discard")
  public String discard(@PathVariable String token, Principal principal, RedirectAttributes redirectAttributes) {
    imports.staging().find(token, principal.getName()).ifPresent(staged -> imports.staging().discard(token));
    redirectAttributes.addFlashAttribute("successMessage", "The uploaded file was discarded; nothing was changed.");
    return "redirect:/sync";
  }

  /**
   * Writes a fresh sync file to a scratch file under the work directory inside the export's
   * snapshot transaction, then streams that file to the browser: the database connection and
   * the REPEATABLE READ snapshot are held for as long as the disk takes, never for as long as
   * the download. The export is recorded once the whole file has gone out. A READ_ONLY node
   * may export too; the page warns that its file carries no edits worth passing on.
   */
  @PostMapping("/export")
  public void export(HttpServletRequest request, HttpServletResponse response) throws IOException {
    Instant now = Instant.now(clock);
    String fileName = SyncFileNames.exportName(nodeService.current().getName(), now, clock.getZone());
    Path scratch = imports.staging().scratch("export-");
    try {
      try (OutputStream out = Files.newOutputStream(scratch)) {
        exporter.export(out, false);
      } catch (SyncRefusedException e) { // another operation holds the lock: back to the page with the reason
        String page = request.getContextPath() + "/sync";
        RequestContextUtils.getOutputFlashMap(request).put("errorMessage", e.getMessage());
        RequestContextUtils.saveOutputFlashMap(page, request, response);
        response.sendRedirect(page);
        return;
      }
      response.setContentType("application/zip");
      response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
          ContentDisposition.attachment().filename(fileName).build().toString());
      response.setContentLengthLong(Files.size(scratch));
      Files.copy(scratch, response.getOutputStream());
      response.flushBuffer();
    } finally {
      Files.deleteIfExists(scratch);
    }
    nodeService.markExported(now);
    LOG.info("Sync file exported: {}", fileName);
  }

  @PostMapping("/backup")
  public String backup(RedirectAttributes redirectAttributes) throws IOException {
    try {
      Path written = backups.writeAndPrune("manual");
      redirectAttributes.addFlashAttribute("successMessage", "Backup written: " + written.getFileName());
    } catch (SyncRefusedException e) {
      redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
    } catch (IOException | UncheckedIOException e) {
      LOG.warn("The manual backup could not be written", e);
      redirectAttributes.addFlashAttribute("errorMessage", FAULT_MESSAGE);
    }
    return "redirect:/sync";
  }

  @GetMapping("/backup/{file}")
  public ResponseEntity<Resource> download(@PathVariable String file) {
    return backups.resolve(file)
        .map(path -> ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(path.getFileName().toString()).build().toString())
            .body((Resource) new FileSystemResource(path)))
        .orElseGet(() -> ResponseEntity.notFound().build());
  }
}
