package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.Intent;
import android.os.Environment;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.ui.AuditLogViewModel;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Android view adapter for paginated audit browsing and redacted share/file export. */
final class AuditLogPanel extends LinearLayout {
  private final AuditLogViewModel viewModel;
  private final TextView entriesView;
  private final TextView pageView;
  private final TextView statusView;
  private final Button previousButton;
  private final Button nextButton;

  AuditLogPanel(Context context, AuditLogViewModel viewModel) {
    super(context);
    this.viewModel = viewModel;
    setOrientation(VERTICAL);

    addLabel("Audit log");
    entriesView = new TextView(context);
    addView(entriesView);
    pageView = new TextView(context);
    addView(pageView);
    previousButton = addButton("Previous page", view -> previousPage());
    nextButton = addButton("Next page", view -> nextPage());
    addButton("Refresh audit", view -> refreshFromStorage());
    addButton("Share audit export", view -> shareExport());
    addButton("Save audit export file", view -> saveExportFile());
    statusView = new TextView(context);
    addView(statusView);
    render();
  }

  void refresh() {
    render();
  }

  private void refreshFromStorage() {
    viewModel.refresh();
    render();
  }

  private void previousPage() {
    viewModel.previousPage();
    render();
  }

  private void nextPage() {
    viewModel.nextPage();
    render();
  }

  private void render() {
    entriesView.setText(viewModel.view());
    pageView.setText("Page " + viewModel.pageNumber());
    previousButton.setEnabled(viewModel.hasPrevious());
    nextButton.setEnabled(viewModel.hasNext());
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

  private void addLabel(String text) {
    TextView label = new TextView(getContext());
    label.setText(text);
    addView(label);
  }

  private Button addButton(String label, View.OnClickListener listener) {
    Button button = new Button(getContext());
    button.setAllCaps(false);
    button.setText(label);
    button.setOnClickListener(listener);
    addView(button);
    return button;
  }

  private void setStatus(String text) {
    statusView.setText(text);
  }
}
