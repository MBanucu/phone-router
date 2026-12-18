package dev.mbanucu.phonerouter;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.ui.RouteEditorViewModel;
import dev.mbanucu.phonerouter.core.ui.RouteForm;
import dev.mbanucu.phonerouter.core.ui.RouteTemplate;
import dev.mbanucu.phonerouter.core.ui.RouteTemplates;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Grouped route editor: Basics, Tunnel, Handover and Access cards with confirmed deletion. */
final class RouteEditorPanel extends LinearLayout {
  interface Listener {
    void saved(String routeName);

    void deleted(String routeName);
  }

  private record Choice(String wire, String label) {
    @Override
    public String toString() {
      return label;
    }
  }

  private final RouteEditorViewModel viewModel;
  private final Listener listener;
  private final EditText nameInput;
  private final EditText publicPathInput;
  private final EditText upstreamInput;
  private final EditText notesInput;
  private final Spinner providerSpinner;
  private final Spinner protocolSpinner;
  private final Spinner authSpinner;
  private final Spinner statusSpinner;
  private final Spinner tunnelProviderSpinner;
  private final Spinner resolutionSpinner;
  private final Spinner tunnelOwnerSpinner;
  private final Spinner updateModeSpinner;
  private final Spinner handoverModeSpinner;
  private final Spinner shortcutModeSpinner;
  private final TextView errorsView;
  private final TextView statusView;

  RouteEditorPanel(Context context, RouteEditorViewModel viewModel, Listener listener) {
    super(context);
    this.viewModel = viewModel;
    this.listener = listener;
    setOrientation(VERTICAL);

    if (viewModel.editingName().isEmpty()) {
      addPresets();
    }
    LinearLayout basics = addGroup("Basics", "What clients ask for, and where it lands.");
    nameInput = addTextInput(basics, "Name", null);
    publicPathInput = addTextInput(basics, "Public path", null);
    upstreamInput =
        addTextInput(basics, "Upstream", "Host:port of the real service on the gadget.");
    protocolSpinner =
        addChoiceSpinner(
            basics,
            "Protocol",
            choices(Protocol.values(), Protocol::wireValue, RouteEditorPanel::protocolLabel));
    addView(basics);

    LinearLayout tunnel = addGroup("Tunnel", "Who provides the ephemeral endpoint.");
    providerSpinner =
        addChoiceSpinner(
            tunnel,
            "Provider",
            choices(Provider.values(), Provider::wireValue, value -> value.wireValue()));
    tunnelProviderSpinner =
        addChoiceSpinner(
            tunnel,
            "Tunnel provider",
            choices(
                TunnelProvider.values(), TunnelProvider::wireValue, value -> value.wireValue()));
    resolutionSpinner =
        addChoiceSpinner(
            tunnel,
            "Resolution",
            choices(
                ResolutionMode.values(),
                ResolutionMode::wireValue,
                RouteEditorPanel::resolutionLabel));
    tunnelOwnerSpinner =
        addChoiceSpinner(
            tunnel,
            "Tunnel owner",
            choices(TunnelOwner.values(), TunnelOwner::wireValue, RouteEditorPanel::ownerLabel));
    addView(tunnel);

    LinearLayout handover = addGroup("Handover", "How the next endpoint replaces the current one.");
    updateModeSpinner =
        addChoiceSpinner(
            handover,
            "Update mode",
            choices(UpdateMode.values(), UpdateMode::wireValue, RouteEditorPanel::updateLabel));
    handoverModeSpinner =
        addChoiceSpinner(
            handover,
            "Handover mode",
            choices(
                HandoverMode.values(), HandoverMode::wireValue, RouteEditorPanel::handoverLabel));
    addView(handover);

    LinearLayout access = addGroup("Access", "Who may resolve, and from where.");
    authSpinner =
        addChoiceSpinner(
            access,
            "Auth",
            choices(AuthMode.values(), AuthMode::wireValue, RouteEditorPanel::authLabel));
    shortcutModeSpinner =
        addChoiceSpinner(
            access,
            "Local shortcuts",
            choices(
                ShortcutMode.values(), ShortcutMode::wireValue, RouteEditorPanel::shortcutLabel));
    statusSpinner =
        addChoiceSpinner(
            access,
            "Status",
            choices(RouteStatus.values(), RouteStatus::wireValue, RouteEditorPanel::statusLabel));
    notesInput = addTextInput(access, "Notes", null);
    addView(access);

    addSaveButton();
    if (viewModel.editingName().isPresent()) {
      addDeleteButton();
    }
    errorsView = AppTheme.text(context, "", 13f, AppTheme.RED, false);
    errorsView.setPadding(0, AppTheme.dp(context, 8), 0, 0);
    addView(errorsView);
    statusView = AppTheme.text(context, "", 12f, AppTheme.TEXT_MUTED, false);
    statusView.setPadding(0, AppTheme.dp(context, 6), 0, 0);
    addView(statusView);
    populateForm();
  }

  private void addPresets() {
    LinearLayout card = AppTheme.card(getContext());
    card.addView(AppTheme.text(getContext(), "Presets", 16f, AppTheme.TEXT_PRIMARY, true));
    card.addView(
        AppTheme.body(
            getContext(), "Fill the form only; nothing is saved until you tap Save route."));
    HorizontalScrollView scroll = new HorizontalScrollView(getContext());
    LinearLayout buttons = new LinearLayout(getContext());
    buttons.setOrientation(HORIZONTAL);
    for (RouteTemplate template : RouteTemplates.all()) {
      Button button =
          AppTheme.button(
              getContext(), template.title(), AppTheme.BUTTON, view -> applyTemplate(template));
      LinearLayout.LayoutParams params =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      params.rightMargin = AppTheme.dp(getContext(), 8);
      params.topMargin = AppTheme.dp(getContext(), 10);
      buttons.addView(button, params);
    }
    scroll.addView(buttons);
    card.addView(scroll);
    addView(card);
  }

  private LinearLayout addGroup(String title, String helper) {
    LinearLayout card = AppTheme.card(getContext());
    card.addView(AppTheme.text(getContext(), title, 16f, AppTheme.TEXT_PRIMARY, true));
    card.addView(AppTheme.body(getContext(), helper));
    return card;
  }

  private EditText addTextInput(LinearLayout parent, String label, String helper) {
    Context context = getContext();
    parent.addView(fieldLabel(label));
    EditText input = new EditText(context);
    input.setSingleLine(true);
    input.setTextColor(AppTheme.TEXT_PRIMARY);
    input.setHintTextColor(AppTheme.TEXT_MUTED);
    input.setBackground(
        AppTheme.rounded(context, AppTheme.SURFACE_ALT, AppTheme.SURFACE_BORDER, 10));
    int padding = AppTheme.dp(context, 12);
    input.setPadding(padding, padding, padding, padding);
    input.setMinimumHeight(AppTheme.dp(context, 44));
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    params.topMargin = AppTheme.dp(context, 6);
    parent.addView(input, params);
    if (helper != null) {
      TextView helperView = AppTheme.text(context, helper, 12f, AppTheme.TEXT_MUTED, false);
      helperView.setPadding(0, AppTheme.dp(context, 4), 0, 0);
      parent.addView(helperView);
    }
    return input;
  }

  private Spinner addChoiceSpinner(LinearLayout parent, String label, List<Choice> values) {
    Context context = getContext();
    parent.addView(fieldLabel(label));
    Spinner spinner = new Spinner(context);
    ArrayAdapter<Choice> adapter =
        new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, values);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    spinner.setAdapter(adapter);
    spinner.setBackground(
        AppTheme.rounded(context, AppTheme.SURFACE_ALT, AppTheme.SURFACE_BORDER, 10));
    spinner.setMinimumHeight(AppTheme.dp(context, 44));
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    params.topMargin = AppTheme.dp(context, 6);
    parent.addView(spinner, params);
    return spinner;
  }

  private TextView fieldLabel(String label) {
    TextView view = AppTheme.text(getContext(), label, 12f, AppTheme.TEXT_SECONDARY, true);
    view.setPadding(0, AppTheme.dp(getContext(), 12), 0, 0);
    return view;
  }

  private void addSaveButton() {
    Button button =
        AppTheme.button(getContext(), "Save route", AppTheme.BUTTON, view -> saveRoute());
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    params.topMargin = AppTheme.dp(getContext(), 4);
    addView(button, params);
  }

  private void addDeleteButton() {
    Button button = AppTheme.dangerButton(getContext(), "Delete route...", view -> confirmDelete());
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    params.topMargin = AppTheme.dp(getContext(), 8);
    addView(button, params);
  }

  private void applyTemplate(RouteTemplate template) {
    viewModel.applyTemplate(template);
    populateForm();
    setStatus("Loaded preset (not saved): " + template.title());
  }

  private void saveRoute() {
    List<String> errors = viewModel.save(readForm());
    populateForm();
    if (errors.isEmpty()) {
      listener.saved(viewModel.editingName().orElse(viewModel.form().name()));
      return;
    }
    setStatus("Fix route errors");
  }

  private void confirmDelete() {
    String name = viewModel.editingName().orElse(viewModel.form().name());
    new AlertDialog.Builder(getContext())
        .setTitle("Delete route")
        .setMessage("Delete route " + name + "?")
        .setPositiveButton(
            "Delete",
            (dialog, which) -> {
              List<String> errors = viewModel.delete(name);
              if (errors.isEmpty()) {
                listener.deleted(name);
                return;
              }
              populateForm();
              setStatus("Cannot delete route");
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void populateForm() {
    RouteForm form = viewModel.form();
    nameInput.setText(form.name());
    selectWire(providerSpinner, form.provider());
    selectWire(protocolSpinner, form.protocol());
    publicPathInput.setText(form.publicPath());
    upstreamInput.setText(form.upstream());
    selectWire(authSpinner, form.auth());
    selectWire(statusSpinner, form.status());
    selectWire(tunnelProviderSpinner, form.tunnelProvider());
    selectWire(resolutionSpinner, form.resolution());
    selectWire(tunnelOwnerSpinner, form.tunnelOwner());
    selectWire(updateModeSpinner, form.updateMode());
    selectWire(handoverModeSpinner, form.handoverMode());
    selectWire(shortcutModeSpinner, form.shortcutMode());
    notesInput.setText(form.notes());
    nameInput.setEnabled(viewModel.editingName().isEmpty());
    errorsView.setText(String.join("\n", viewModel.errors()));
    errorsView.setVisibility(viewModel.errors().isEmpty() ? View.GONE : View.VISIBLE);
  }

  private static void selectWire(Spinner spinner, String value) {
    if (value == null || value.isEmpty()) {
      spinner.setSelection(0);
      return;
    }
    spinner.setSelection(indexOf(spinner, value));
  }

  private RouteForm readForm() {
    return new RouteForm(
        nameInput.getText().toString(),
        spinnerValue(providerSpinner),
        spinnerValue(protocolSpinner),
        publicPathInput.getText().toString(),
        upstreamInput.getText().toString(),
        spinnerValue(authSpinner),
        spinnerValue(statusSpinner),
        spinnerValue(tunnelProviderSpinner),
        spinnerValue(resolutionSpinner),
        spinnerValue(tunnelOwnerSpinner),
        spinnerValue(updateModeSpinner),
        spinnerValue(handoverModeSpinner),
        spinnerValue(shortcutModeSpinner),
        notesInput.getText().toString());
  }

  private static String spinnerValue(Spinner spinner) {
    Object selected = spinner.getSelectedItem();
    if (selected instanceof Choice choice) {
      return choice.wire();
    }
    return "";
  }

  private static int indexOf(Spinner spinner, String value) {
    for (int index = 0; index < spinner.getCount(); index++) {
      Object item = spinner.getItemAtPosition(index);
      if (item instanceof Choice choice && choice.wire().equals(value)) {
        return index;
      }
    }
    throw new IllegalArgumentException("unknown route form value: " + value);
  }

  private void setStatus(String text) {
    statusView.setText(text);
  }

  private static <E extends Enum<E>> List<Choice> choices(
      E[] values, Function<E, String> wire, Function<E, String> label) {
    List<Choice> choices = new ArrayList<>();
    for (E value : values) {
      choices.add(new Choice(wire.apply(value), label.apply(value)));
    }
    return choices;
  }

  private static String protocolLabel(Protocol protocol) {
    return protocol.wireValue();
  }

  private static String authLabel(AuthMode auth) {
    return switch (auth) {
      case GATEWAY_LOGIN -> "gateway login";
      case PER_SERVICE_TOKEN -> "token required";
      case SERVICE_OWN_AUTH -> "service's own auth";
      case PUBLIC -> "public";
    };
  }

  private static String statusLabel(RouteStatus status) {
    return switch (status) {
      case DRAFT -> "draft";
      case ACTIVE -> "enabled";
      case PAUSED -> "paused";
    };
  }

  private static String shortcutLabel(ShortcutMode mode) {
    return switch (mode) {
      case AUTO -> "auto (loopback / LAN first)";
      case NEVER -> "never (no local shortcuts)";
      case LOCAL_ONLY -> "local-only (LAN shortcut only)";
    };
  }

  private static String resolutionLabel(ResolutionMode mode) {
    return switch (mode) {
      case REDIRECT -> "redirect";
      case DIRECTORY -> "directory JSON";
      case DNS_CNAME -> "DNS CNAME";
      case DNS_TXT -> "DNS TXT";
      case PROXY_FALLBACK -> "proxy fallback";
    };
  }

  private static String ownerLabel(TunnelOwner owner) {
    return switch (owner) {
      case SUPERVISED -> "supervised (phone)";
      case SERVICE -> "service (gadget-managed)";
      case PHONE -> "phone-managed";
    };
  }

  private static String updateLabel(UpdateMode mode) {
    return switch (mode) {
      case PUSH_PULL -> "push + pull";
      case PULL_ONLY -> "pull only";
      case PUSH_WEBHOOK -> "push + webhook";
    };
  }

  private static String handoverLabel(HandoverMode mode) {
    return switch (mode) {
      case ACK_BARRIER -> "ACK-gated, make-before-break";
      case OVERLAP_TIMER -> "overlap timer";
      case IMMEDIATE -> "immediate";
    };
  }
}
