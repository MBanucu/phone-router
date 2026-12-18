package dev.mbanucu.phonerouter;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.view.View;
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
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.ui.RouteEditorViewModel;
import dev.mbanucu.phonerouter.core.ui.RouteForm;
import dev.mbanucu.phonerouter.core.ui.RouteTemplate;
import dev.mbanucu.phonerouter.core.ui.RouteTemplates;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** Android view adapter for route presets, add/edit form and confirmed deletions. */
final class RouteEditorPanel extends LinearLayout {
  private final RouteEditorViewModel viewModel;
  private final LinearLayout routeList;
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

  RouteEditorPanel(Context context, RouteEditorViewModel viewModel) {
    super(context);
    this.viewModel = viewModel;
    setOrientation(VERTICAL);

    addLabel("Routes");
    addPresets();
    addNewRouteButton();
    routeList = new LinearLayout(context);
    routeList.setOrientation(VERTICAL);
    addView(routeList);

    addLabel("Route form");
    nameInput = addTextInput("Name");
    providerSpinner = addSpinner("Provider", wireValues(Provider.values(), Provider::wireValue));
    protocolSpinner = addSpinner("Protocol", wireValues(Protocol.values(), Protocol::wireValue));
    publicPathInput = addTextInput("Public path (/name)");
    upstreamInput = addTextInput("Upstream");
    authSpinner = addSpinner("Auth", wireValues(AuthMode.values(), AuthMode::wireValue));
    statusSpinner = addSpinner("Status", wireValues(RouteStatus.values(), RouteStatus::wireValue));
    tunnelProviderSpinner =
        addSpinner(
            "Tunnel provider", wireValues(TunnelProvider.values(), TunnelProvider::wireValue));
    resolutionSpinner =
        addSpinner("Resolution", wireValues(ResolutionMode.values(), ResolutionMode::wireValue));
    tunnelOwnerSpinner =
        addSpinner("Tunnel owner", wireValues(TunnelOwner.values(), TunnelOwner::wireValue));
    updateModeSpinner =
        addSpinner("Update mode", wireValues(UpdateMode.values(), UpdateMode::wireValue));
    handoverModeSpinner =
        addSpinner("Handover mode", wireValues(HandoverMode.values(), HandoverMode::wireValue));
    shortcutModeSpinner =
        addSpinner("Shortcut mode", wireValues(ShortcutMode.values(), ShortcutMode::wireValue));
    notesInput = addTextInput("Notes");
    addSaveButton();
    errorsView = new TextView(context);
    addView(errorsView);
    statusView = new TextView(context);
    addView(statusView);

    populateForm();
    refreshRouteList();
  }

  void refresh() {
    refreshRouteList();
  }

  private void addPresets() {
    addLabel("Route templates (presets fill the form only)");
    HorizontalScrollView scroll = new HorizontalScrollView(getContext());
    LinearLayout buttons = new LinearLayout(getContext());
    buttons.setOrientation(HORIZONTAL);
    for (RouteTemplate template : RouteTemplates.all()) {
      Button button = new Button(getContext());
      button.setAllCaps(false);
      button.setText(template.title());
      button.setOnClickListener(view -> applyTemplate(template));
      buttons.addView(button);
    }
    scroll.addView(buttons);
    addView(scroll);
  }

  private void addNewRouteButton() {
    Button button = new Button(getContext());
    button.setText("New route");
    button.setOnClickListener(view -> {
      viewModel.beginCreate();
      populateForm();
      setStatus("New route");
    });
    addView(button);
  }

  private void addSaveButton() {
    Button button = new Button(getContext());
    button.setText("Save route");
    button.setOnClickListener(view -> saveRoute());
    addView(button);
  }

  private void addLabel(String text) {
    TextView label = new TextView(getContext());
    label.setText(text);
    addView(label);
  }

  private EditText addTextInput(String label) {
    addLabel(label);
    EditText input = new EditText(getContext());
    input.setSingleLine(true);
    addView(input);
    return input;
  }

  private Spinner addSpinner(String label, String[] values) {
    addLabel(label);
    Spinner spinner = new Spinner(getContext());
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(getContext(), android.R.layout.simple_spinner_item, values);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    spinner.setAdapter(adapter);
    addView(spinner);
    return spinner;
  }

  private static <E extends Enum<E>> String[] wireValues(E[] values, Function<E, String> wire) {
    return Arrays.stream(values).map(wire).toArray(String[]::new);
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
      refreshRouteList();
      setStatus("Saved route");
    } else {
      setStatus("Fix route errors");
    }
  }

  private void editRoute(String name) {
    viewModel.beginEdit(name);
    populateForm();
    if (viewModel.errors().isEmpty()) {
      setStatus("Editing route: " + name);
    } else {
      setStatus("Cannot edit route");
    }
  }

  private void confirmDelete(String name) {
    new AlertDialog.Builder(getContext())
        .setTitle("Delete route")
        .setMessage("Delete route " + name + "?")
        .setPositiveButton(
            "Delete",
            (dialog, which) -> {
              List<String> errors = viewModel.delete(name);
              populateForm();
              if (errors.isEmpty()) {
                refreshRouteList();
                setStatus("Deleted route: " + name);
              } else {
                setStatus("Cannot delete route");
              }
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void refreshRouteList() {
    routeList.removeAllViews();
    List<Route> routes = viewModel.listedRoutes();
    if (routes.isEmpty()) {
      TextView empty = new TextView(getContext());
      empty.setText("No routes yet");
      routeList.addView(empty);
      return;
    }
    for (Route route : routes) {
      routeList.addView(createRouteRow(route));
    }
  }

  private View createRouteRow(Route route) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    TextView details = new TextView(getContext());
    details.setText(
        route.name()
            + "\n"
            + route.publicPath()
            + " -> "
            + route.upstream()
            + "\n"
            + route.provider().wireValue()
            + "/"
            + route.protocol().wireValue()
            + " "
            + route.status().wireValue());
    row.addView(details);
    Button edit = new Button(getContext());
    edit.setText("Edit");
    edit.setOnClickListener(view -> editRoute(route.name()));
    row.addView(edit);
    Button delete = new Button(getContext());
    delete.setText("Delete");
    delete.setOnClickListener(view -> confirmDelete(route.name()));
    row.addView(delete);
    return row;
  }

  private void populateForm() {
    RouteForm form = viewModel.form();
    nameInput.setText(form.name());
    providerSpinner.setSelection(indexOf(providerSpinner, form.provider()));
    protocolSpinner.setSelection(indexOf(protocolSpinner, form.protocol()));
    publicPathInput.setText(form.publicPath());
    upstreamInput.setText(form.upstream());
    authSpinner.setSelection(indexOf(authSpinner, form.auth()));
    statusSpinner.setSelection(indexOf(statusSpinner, form.status()));
    tunnelProviderSpinner.setSelection(indexOf(tunnelProviderSpinner, form.tunnelProvider()));
    resolutionSpinner.setSelection(indexOf(resolutionSpinner, form.resolution()));
    tunnelOwnerSpinner.setSelection(indexOf(tunnelOwnerSpinner, form.tunnelOwner()));
    updateModeSpinner.setSelection(indexOf(updateModeSpinner, form.updateMode()));
    handoverModeSpinner.setSelection(indexOf(handoverModeSpinner, form.handoverMode()));
    shortcutModeSpinner.setSelection(indexOf(shortcutModeSpinner, form.shortcutMode()));
    notesInput.setText(form.notes());
    nameInput.setEnabled(viewModel.editingName().isEmpty());
    errorsView.setText(String.join("\n", viewModel.errors()));
    errorsView.setTextColor(viewModel.errors().isEmpty() ? Color.DKGRAY : Color.rgb(176, 0, 32));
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
    return Optional.ofNullable(spinner.getSelectedItem()).map(Object::toString).orElse("");
  }

  private static int indexOf(Spinner spinner, String value) {
    for (int index = 0; index < spinner.getCount(); index++) {
      if (spinner.getItemAtPosition(index).toString().equals(value)) {
        return index;
      }
    }
    throw new IllegalArgumentException("unknown route form value: " + value);
  }

  private void setStatus(String text) {
    statusView.setText(text);
  }
}
