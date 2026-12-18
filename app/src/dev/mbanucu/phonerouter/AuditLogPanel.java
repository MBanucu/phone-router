package dev.mbanucu.phonerouter;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Environment;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.ui.AuditCategory;
import dev.mbanucu.phonerouter.core.ui.AuditLogViewModel;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;

/**
 * Android view adapter for filterable actor-tagged audit browsing and redacted share/file export.
 */
final class AuditLogPanel extends LinearLayout {
  private final AuditLogViewModel viewModel;
  private TextView statusView;

  AuditLogPanel(Context context, AuditLogViewModel viewModel) {
    super(context);
    this.viewModel = viewModel;
    setOrientation(VERTICAL);
    setBackgroundColor(AppTheme.BACKGROUND);
    render();
  }

  void refresh() {
    render();
  }

  private void render() {
    removeAllViews();
    addView(buildHeader());
    addView(buildFilterChips());
    if (viewModel.entries().isEmpty()) {
      TextView empty = AppTheme.body(getContext(), "No audit entries yet");
      empty.setPadding(0, AppTheme.dp(getContext(), 12), 0, 0);
      addView(empty);
    } else {
      for (AuditEntry entry : viewModel.entries()) {
        addView(buildEntryCard(entry));
      }
    }
    if (viewModel.hasNext()) {
      Button older =
          AppTheme.button(
              getContext(),
              "Load older entries",
              AppTheme.BUTTON,
              clicked -> {
                viewModel.nextPage();
                render();
              });
      LinearLayout.LayoutParams params =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      params.topMargin = AppTheme.dp(getContext(), 4);
      addView(older, params);
    }
    statusView = AppTheme.body(getContext(), "");
    addView(statusView);
  }

  private LinearLayout buildHeader() {
    LinearLayout header = new LinearLayout(getContext());
    header.setOrientation(HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout titleColumn = new LinearLayout(getContext());
    titleColumn.setOrientation(VERTICAL);
    titleColumn.addView(AppTheme.headline(getContext(), "Audit log"));
    titleColumn.addView(
        AppTheme.body(
            getContext(), "Every state change, whoever made it \u2014 UI, gadget, or adb."));
    LinearLayout.LayoutParams titleParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    header.addView(titleColumn, titleParams);
    Button export =
        AppTheme.button(getContext(), "Export", AppTheme.BUTTON, clicked -> showExportChoices());
    LinearLayout.LayoutParams exportParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    exportParams.leftMargin = AppTheme.dp(getContext(), 8);
    header.addView(export, exportParams);
    return header;
  }

  private HorizontalScrollView buildFilterChips() {
    HorizontalScrollView scroll = new HorizontalScrollView(getContext());
    scroll.setHorizontalScrollBarEnabled(false);
    scroll.setLayoutParams(
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    row.setPadding(0, AppTheme.dp(getContext(), 10), 0, AppTheme.dp(getContext(), 4));
    for (AuditCategory category : AuditCategory.values()) {
      boolean selected = category == viewModel.category();
      TextView chip =
          AppTheme.pill(
              getContext(), category.label(), selected ? AppTheme.ACCENT : AppTheme.TEXT_MUTED);
      chip.setClickable(true);
      chip.setFocusable(true);
      LinearLayout.LayoutParams params =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      params.rightMargin = AppTheme.dp(getContext(), 8);
      chip.setOnClickListener(clicked -> {
        viewModel.setCategory(category);
        render();
      });
      row.addView(chip, params);
    }
    scroll.addView(row);
    return scroll;
  }

  private LinearLayout buildEntryCard(AuditEntry entry) {
    LinearLayout card = AppTheme.card(getContext());
    LinearLayout header = new LinearLayout(getContext());
    header.setOrientation(HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView action =
        AppTheme.text(getContext(), entry.action().wireValue(), 15f, AppTheme.TEXT_PRIMARY, true);
    header.addView(
        action, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    header.addView(
        AppTheme.text(
            getContext(),
            Instant.ofEpochMilli(entry.occurredAt()).toString(),
            11f,
            AppTheme.TEXT_MUTED,
            false));
    card.addView(header);
    card.addView(
        AppTheme.body(
            getContext(),
            "service: " + entry.service() + " \u00b7 generation: " + entry.generation()));
    card.addView(
        AppTheme.text(getContext(), "actor: " + entry.actor(), 12f, AppTheme.ACCENT, true));
    if (!entry.reason().isEmpty()) {
      card.addView(AppTheme.body(getContext(), entry.reason()));
    }
    return card;
  }

  private void showExportChoices() {
    new AlertDialog.Builder(getContext())
        .setTitle("Export audit")
        .setItems(
            new String[] {"Share audit export", "Save audit export file"},
            (dialog, which) -> {
              if (which == 0) {
                shareExport();
              } else {
                saveExportFile();
              }
            })
        .show();
  }

  private void shareExport() {
    Intent send = new Intent(Intent.ACTION_SEND);
    send.setType("text/plain");
    send.putExtra(Intent.EXTRA_SUBJECT, "phone-router audit export");
    send.putExtra(Intent.EXTRA_TEXT, viewModel.exportText());
    getContext().startActivity(Intent.createChooser(send, "Share audit export"));
    setStatus("Audit export ready to share");
  }

  private void saveExportFile() {
    try {
      File target = exportFile();
      Files.writeString(target.toPath(), viewModel.exportText(), StandardCharsets.UTF_8);
      setStatus("Saved audit export: " + target.getAbsolutePath());
    } catch (IOException error) {
      setStatus("Audit export failed: " + error.getMessage());
    }
  }

  private File exportFile() throws IOException {
    File directory = getContext().getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
    if (directory == null) {
      directory = getContext().getCacheDir();
    }
    if (!directory.exists() && !directory.mkdirs()) {
      throw new IOException("cannot create export directory: " + directory);
    }
    return new File(directory, AuditLogViewModel.EXPORT_FILE_NAME);
  }

  private void setStatus(String text) {
    if (statusView != null) {
      statusView.setText(text);
    }
  }
}
