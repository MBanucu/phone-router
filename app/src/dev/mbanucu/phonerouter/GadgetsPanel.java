package dev.mbanucu.phonerouter;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.ui.GadgetAuditEntries;
import dev.mbanucu.phonerouter.core.ui.GadgetConnectionState;
import dev.mbanucu.phonerouter.core.ui.GadgetCreateFormValidator;
import dev.mbanucu.phonerouter.core.ui.GadgetCreateValidation;
import dev.mbanucu.phonerouter.core.ui.GadgetDetailView;
import dev.mbanucu.phonerouter.core.ui.GadgetListTile;
import dev.mbanucu.phonerouter.core.ui.GadgetListView;
import dev.mbanucu.phonerouter.core.ui.GadgetRouteView;
import dev.mbanucu.phonerouter.core.ui.GadgetsNavigation;
import dev.mbanucu.phonerouter.core.ui.GadgetsViewModel;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Gadgets screen: clickable list tiles plus an Add gadget tile, a detail page with connection/token
 * and route/endpoint info plus Copy/Audit/confirmed Revoke actions, and a create flow whose
 * plaintext token is revealed once.
 */
final class GadgetsPanel extends LinearLayout {
  interface Actions {
    Optional<IssuedGadgetToken> createToken(String name, Provider provider);

    Optional<Gadget> revokeGadget(String name);

    void dismissReveal();

    void copyText(String label, String text);

    List<AuditEntry> auditEntries(String gadgetName, List<String> ownedServices);
  }

  private final Actions actions;
  private final GadgetsViewModel viewModel = new GadgetsViewModel();
  private final GadgetsNavigation navigation = new GadgetsNavigation();
  private final ScrollView scroll;
  private final LinearLayout page;
  private final LinearLayout footer;
  private AppStateSnapshot snapshot;
  private long lastNow = System.currentTimeMillis();
  private EditText nameInput;
  private Spinner providerSpinner;
  private TextView formErrors;

  GadgetsPanel(Context context, Actions actions) {
    super(context);
    this.actions = Objects.requireNonNull(actions, "actions");
    setOrientation(VERTICAL);
    setBackgroundColor(AppTheme.BACKGROUND);
    scroll = new ScrollView(getContext());
    scroll.setFillViewport(true);
    scroll.setLayoutParams(
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    page = new LinearLayout(context);
    page.setOrientation(VERTICAL);
    int pagePaddingX = AppTheme.dp(context, 16);
    page.setPadding(pagePaddingX, AppTheme.dp(context, 4), pagePaddingX, AppTheme.dp(context, 24));
    scroll.addView(page);
    addView(scroll);
    footer = new LinearLayout(context);
    footer.setOrientation(VERTICAL);
    int footerPaddingX = AppTheme.dp(context, 16);
    footer.setPadding(
        footerPaddingX, AppTheme.dp(context, 8), footerPaddingX, AppTheme.dp(context, 12));
    footer.setBackgroundColor(AppTheme.BACKGROUND);
    footer.addView(buildAddGadgetFooter());
    addView(footer);
    viewModel.replace(List.of(), ServiceListSnapshot.empty(), List.of());
    renderList(lastNow);
  }

  void refresh(AppStateSnapshot snapshot, long now) {
    Objects.requireNonNull(snapshot, "snapshot");
    this.snapshot = snapshot;
    lastNow = now;
    viewModel.replace(snapshot.gadgets(), snapshot.services(), snapshot.gadgetPresence());
    if (navigation.page() == GadgetsNavigation.Page.LIST) {
      renderList(now);
    } else if (navigation.page() == GadgetsNavigation.Page.DETAIL) {
      renderDetail(navigation.gadgetName().orElse(""), now);
    } else if (navigation.page() == GadgetsNavigation.Page.REVEAL) {
      renderReveal();
    }
  }

  private void renderList(long now) {
    page.removeAllViews();
    footer.setVisibility(VISIBLE);
    GadgetListView view = viewModel.list(now);
    LinearLayout heading = new LinearLayout(getContext());
    heading.setOrientation(VERTICAL);
    heading.addView(AppTheme.headline(getContext(), view.countLabel()));
    heading.addView(
        AppTheme.body(
            getContext(),
            "Each token lets one gadget register routes \u00b7 tap a gadget for details and"
                + " actions"));
    page.addView(heading);
    if (view.empty()) {
      TextView empty = AppTheme.body(getContext(), view.emptyText());
      empty.setPadding(0, AppTheme.dp(getContext(), 12), 0, 0);
      page.addView(empty);
    }
    int gap = AppTheme.dp(getContext(), 12);
    for (GadgetListTile item : view.tiles()) {
      LinearLayout tile = new LinearLayout(getContext());
      tile.setOrientation(HORIZONTAL);
      tile.setGravity(Gravity.CENTER_VERTICAL);
      int padding = AppTheme.dp(getContext(), 16);
      tile.setPadding(padding, padding, padding, padding);
      tile.setBackground(
          AppTheme.rounded(getContext(), AppTheme.SURFACE, AppTheme.SURFACE_BORDER, 16));
      LinearLayout.LayoutParams tileParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      tileParams.topMargin = gap;
      tile.setLayoutParams(tileParams);
      tile.addView(AppTheme.text(getContext(), "\u25CF", 14f, stateColor(item.state()), false));
      LinearLayout textColumn = new LinearLayout(getContext());
      textColumn.setOrientation(VERTICAL);
      LinearLayout.LayoutParams columnParams =
          new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      columnParams.leftMargin = AppTheme.dp(getContext(), 12);
      tile.addView(textColumn, columnParams);
      LinearLayout titleRow = new LinearLayout(getContext());
      titleRow.setOrientation(HORIZONTAL);
      titleRow.setGravity(Gravity.CENTER_VERTICAL);
      titleRow.addView(AppTheme.text(getContext(), item.name(), 16f, AppTheme.TEXT_PRIMARY, true));
      TextView pill = AppTheme.pill(getContext(), item.state().label(), stateColor(item.state()));
      LinearLayout.LayoutParams pillParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      pillParams.leftMargin = AppTheme.dp(getContext(), 8);
      titleRow.addView(pill, pillParams);
      textColumn.addView(titleRow);
      textColumn.addView(AppTheme.body(getContext(), item.summary()));
      tile.addView(AppTheme.text(getContext(), "\u203A", 20f, AppTheme.TEXT_MUTED, false));
      tile.setClickable(true);
      tile.setFocusable(true);
      tile.setOnClickListener(clicked -> {
        scroll.scrollTo(0, 0);
        navigation.showDetail(item.name());
        renderDetail(item.name(), lastNow);
      });
      page.addView(tile);
    }

    TextView note =
        AppTheme.text(
            getContext(),
            "Token plaintext is shown once at creation \u2014 on the reveal page, or in the adb"
                + " result. It is never written to logcat or the audit log.",
            12f,
            AppTheme.TEXT_MUTED,
            false);
    note.setPadding(0, AppTheme.dp(getContext(), 12), 0, 0);
    page.addView(note);
  }

  private View buildAddGadgetFooter() {
    LinearLayout addTile = new LinearLayout(getContext());
    addTile.setOrientation(HORIZONTAL);
    addTile.setGravity(Gravity.CENTER_VERTICAL);
    int addPadding = AppTheme.dp(getContext(), 16);
    addTile.setPadding(addPadding, addPadding, addPadding, addPadding);
    addTile.setBackground(
        AppTheme.rounded(getContext(), AppTheme.SURFACE, AppTheme.SURFACE_BORDER, 16));
    addTile.setLayoutParams(
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    TextView plus = AppTheme.text(getContext(), "+", 20f, AppTheme.ACCENT, true);
    plus.setGravity(Gravity.CENTER);
    int plusSize = AppTheme.dp(getContext(), 36);
    plus.setLayoutParams(new LinearLayout.LayoutParams(plusSize, plusSize));
    plus.setBackground(
        AppTheme.rounded(getContext(), AppTheme.SURFACE_ALT, AppTheme.SURFACE_BORDER, 18));
    addTile.addView(plus);
    LinearLayout addColumn = new LinearLayout(getContext());
    addColumn.setOrientation(VERTICAL);
    LinearLayout.LayoutParams addColumnParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    addColumnParams.leftMargin = AppTheme.dp(getContext(), 12);
    addColumn.addView(AppTheme.text(getContext(), "Add gadget", 16f, AppTheme.TEXT_PRIMARY, true));
    addColumn.addView(AppTheme.body(getContext(), "Create a token for a new machine"));
    addTile.addView(addColumn, addColumnParams);
    addTile.addView(AppTheme.text(getContext(), "\u203A", 20f, AppTheme.TEXT_MUTED, false));
    addTile.setClickable(true);
    addTile.setFocusable(true);
    addTile.setOnClickListener(clicked -> {
      scroll.scrollTo(0, 0);
      navigation.create();
      renderCreate();
    });
    return addTile;
  }

  private void renderDetail(String name, long now) {
    page.removeAllViews();
    footer.setVisibility(GONE);
    Optional<GadgetDetailView> found = viewModel.detail(name, now);
    if (found.isEmpty()) {
      navigation.showList();
      renderList(now);
      return;
    }
    GadgetDetailView detail = found.get();
    TextView back = AppTheme.text(getContext(), "\u2039 Gadgets", 13f, AppTheme.ACCENT, true);
    back.setClickable(true);
    back.setOnClickListener(clicked -> {
      scroll.scrollTo(0, 0);
      navigation.back();
      renderList(lastNow);
    });
    page.addView(back);

    LinearLayout header = new LinearLayout(getContext());
    header.setOrientation(HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(0, AppTheme.dp(getContext(), 10), 0, AppTheme.dp(getContext(), 8));
    header.addView(AppTheme.text(getContext(), "\u25CF", 14f, stateColor(detail.state()), false));
    LinearLayout titleColumn = new LinearLayout(getContext());
    titleColumn.setOrientation(VERTICAL);
    LinearLayout.LayoutParams titleParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    titleParams.leftMargin = AppTheme.dp(getContext(), 10);
    titleColumn.addView(AppTheme.headline(getContext(), detail.name()));
    titleColumn.addView(AppTheme.body(getContext(), detail.subtitle()));
    header.addView(titleColumn, titleParams);
    header.addView(AppTheme.pill(getContext(), detail.state().label(), stateColor(detail.state())));
    page.addView(header);

    LinearLayout tokenCard = AppTheme.card(getContext());
    tokenCard.addView(
        AppTheme.text(getContext(), "Connection & token", 16f, AppTheme.TEXT_PRIMARY, true));
    addInfoRow(tokenCard, "Session", detail.session());
    addInfoRow(tokenCard, "Snapshot", detail.snapshot());
    addInfoRow(tokenCard, "Token id", detail.tokenId());
    addInfoRow(tokenCard, "Token created", detail.tokenCreated());
    addInfoRow(tokenCard, "Default provider", detail.defaultProvider());
    page.addView(tokenCard);

    LinearLayout routeCard = AppTheme.card(getContext());
    routeCard.addView(
        AppTheme.text(getContext(), "Routes & endpoint", 16f, AppTheme.TEXT_PRIMARY, true));
    if (detail.routes().isEmpty()) {
      routeCard.addView(AppTheme.body(getContext(), "No routes registered for this gadget"));
    } else {
      routeCard.addView(AppTheme.sectionLabel(getContext(), "Registered routes"));
      for (GadgetRouteView route : detail.routes()) {
        addInfoRow(routeCard, route.name(), route.target());
        TextView summary =
            AppTheme.text(getContext(), route.summary(), 12f, AppTheme.TEXT_MUTED, false);
        summary.setPadding(0, 0, 0, AppTheme.dp(getContext(), 6));
        routeCard.addView(summary);
      }
    }
    addInfoRow(routeCard, "Current endpoint", detail.currentEndpoint());
    addInfoRow(routeCard, "Generation", detail.generation());
    addInfoRow(routeCard, "Endpoint expires", detail.expiry());
    addInfoRow(routeCard, "Health", detail.health());
    page.addView(routeCard);

    boolean tokensAvailable = snapshot != null && snapshot.tokensAvailable();
    boolean active = detail.state() != GadgetConnectionState.REVOKED;
    LinearLayout actionRow = new LinearLayout(getContext());
    actionRow.setOrientation(HORIZONTAL);
    LinearLayout.LayoutParams actionRowParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    actionRowParams.bottomMargin = AppTheme.dp(getContext(), 8);
    actionRow.setLayoutParams(actionRowParams);
    int actionGap = AppTheme.dp(getContext(), 8);
    Button copy =
        AppTheme.button(
            getContext(),
            "Copy token id",
            AppTheme.BUTTON,
            clicked -> actions.copyText("phone-router token id", detail.tokenId()));
    copy.setEnabled(tokensAvailable && active && !"none".equals(detail.tokenId()));
    LinearLayout.LayoutParams copyParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    copyParams.rightMargin = actionGap;
    actionRow.addView(copy, copyParams);
    Button audit =
        AppTheme.button(
            getContext(),
            "Audit entries",
            AppTheme.BUTTON,
            clicked -> {
              List<AuditEntry> entries =
                  actions.auditEntries(detail.name(), viewModel.ownedServices(detail.name()));
              new AlertDialog.Builder(getContext())
                  .setTitle("Audit entries")
                  .setMessage(GadgetAuditEntries.render(entries))
                  .setPositiveButton("Close", null)
                  .show();
            });
    actionRow.addView(
        audit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    page.addView(actionRow);

    Button revoke =
        AppTheme.dangerButton(
            getContext(),
            "Revoke gadget...",
            clicked ->
                new AlertDialog.Builder(getContext())
                    .setTitle("Revoke gadget")
                    .setMessage(
                        "Revoke the token for "
                            + detail.name()
                            + "? Its endpoints and live sessions will be terminated.")
                    .setPositiveButton(
                        "Revoke gadget",
                        (dialog, which) -> {
                          if (actions.revokeGadget(detail.name()).isEmpty()) {
                            showMessage(
                                getContext()
                                    .getString(R.string.message_unknown_gadget, detail.name()));
                            return;
                          }
                          scroll.scrollTo(0, 0);
                          navigation.showList();
                          renderList(lastNow);
                        })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show());
    revoke.setEnabled(tokensAvailable && active);
    LinearLayout.LayoutParams revokeParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    revokeParams.bottomMargin = AppTheme.dp(getContext(), 8);
    page.addView(revoke, revokeParams);
  }

  private void renderCreate() {
    page.removeAllViews();
    footer.setVisibility(GONE);
    TextView back = AppTheme.text(getContext(), "\u2039 Gadgets", 13f, AppTheme.ACCENT, true);
    back.setClickable(true);
    back.setOnClickListener(clicked -> {
      scroll.scrollTo(0, 0);
      navigation.back();
      renderList(lastNow);
    });
    page.addView(back);
    page.addView(AppTheme.headline(getContext(), "Create gadget token"));
    TextView intro = AppTheme.body(getContext(), "Enroll one machine with its own gadget token.");
    intro.setPadding(0, AppTheme.dp(getContext(), 4), 0, AppTheme.dp(getContext(), 8));
    page.addView(intro);

    LinearLayout card = AppTheme.card(getContext());
    card.addView(AppTheme.text(getContext(), "Gadget name", 12f, AppTheme.TEXT_SECONDARY, true));
    nameInput = new EditText(getContext());
    nameInput.setHint("ci-runner");
    nameInput.setSingleLine(true);
    nameInput.setTextColor(AppTheme.TEXT_PRIMARY);
    nameInput.setHintTextColor(AppTheme.TEXT_MUTED);
    nameInput.setBackground(
        AppTheme.rounded(getContext(), AppTheme.SURFACE_ALT, AppTheme.SURFACE_BORDER, 10));
    int inputPadding = AppTheme.dp(getContext(), 12);
    nameInput.setPadding(inputPadding, inputPadding, inputPadding, inputPadding);
    nameInput.setMinimumHeight(AppTheme.dp(getContext(), 44));
    LinearLayout.LayoutParams nameParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    nameParams.topMargin = AppTheme.dp(getContext(), 6);
    card.addView(nameInput, nameParams);
    TextView nameHelper =
        AppTheme.text(
            getContext(),
            "Stable identity: routes register under this name.",
            12f,
            AppTheme.TEXT_MUTED,
            false);
    nameHelper.setPadding(0, AppTheme.dp(getContext(), 4), 0, 0);
    card.addView(nameHelper);

    TextView providerLabel =
        AppTheme.text(getContext(), "Default provider", 12f, AppTheme.TEXT_SECONDARY, true);
    providerLabel.setPadding(0, AppTheme.dp(getContext(), 12), 0, 0);
    card.addView(providerLabel);
    providerSpinner = createProviderSpinner();
    LinearLayout.LayoutParams providerParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    providerParams.topMargin = AppTheme.dp(getContext(), 6);
    card.addView(providerSpinner, providerParams);

    formErrors = AppTheme.text(getContext(), "", 13f, AppTheme.RED, false);
    formErrors.setPadding(0, AppTheme.dp(getContext(), 8), 0, 0);
    formErrors.setVisibility(GONE);
    card.addView(formErrors);

    Button createButton =
        AppTheme.button(
            getContext(),
            "Create token",
            AppTheme.BUTTON,
            clicked -> {
              GadgetCreateValidation validation =
                  GadgetCreateFormValidator.validate(nameInput.getText().toString());
              if (!validation.valid()) {
                formErrors.setText(String.join("\n", validation.errors()));
                formErrors.setVisibility(VISIBLE);
                return;
              }
              int position = Math.max(0, providerSpinner.getSelectedItemPosition());
              Provider provider = Provider.values()[position];
              Optional<IssuedGadgetToken> issued = actions.createToken(validation.name(), provider);
              if (issued.isEmpty()) {
                showMessage(getContext().getString(R.string.message_service_not_running));
                return;
              }
              formErrors.setText("");
              formErrors.setVisibility(GONE);
              navigation.showReveal(issued.get().gadgetName());
              renderReveal();
            });
    createButton.setEnabled(snapshot == null || snapshot.tokensAvailable());
    LinearLayout.LayoutParams createParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    createParams.topMargin = AppTheme.dp(getContext(), 12);
    card.addView(createButton, createParams);
    page.addView(card);
  }

  private void renderReveal() {
    page.removeAllViews();
    footer.setVisibility(GONE);
    String name = navigation.gadgetName().orElse("");
    Optional<String> revealed =
        snapshot == null ? Optional.empty() : snapshot.tokens().revealedGadgetToken();
    TextView back = AppTheme.text(getContext(), "\u2039 Gadgets", 13f, AppTheme.ACCENT, true);
    back.setClickable(true);
    back.setOnClickListener(clicked -> {
      scroll.scrollTo(0, 0);
      actions.dismissReveal();
      navigation.back();
      renderList(lastNow);
    });
    page.addView(back);
    page.addView(AppTheme.headline(getContext(), "New token for " + name));
    if (revealed.isPresent()) {
      TextView note =
          AppTheme.body(
              getContext(),
              "Copy this token now \u2014 "
                  + "shown once"
                  + "; it is never written to logcat or the audit log.");
      note.setPadding(0, AppTheme.dp(getContext(), 4), 0, AppTheme.dp(getContext(), 8));
      page.addView(note);
      LinearLayout tokenCard = AppTheme.card(getContext());
      tokenCard.addView(AppTheme.sectionLabel(getContext(), "Gadget token"));
      TextView tokenView =
          AppTheme.text(getContext(), revealed.get(), 16f, AppTheme.TEXT_PRIMARY, false);
      tokenView.setTypeface(Typeface.MONOSPACE);
      tokenView.setTextIsSelectable(true);
      tokenCard.addView(tokenView);
      page.addView(tokenCard);
      Button copy =
          AppTheme.button(
              getContext(),
              "Copy token",
              AppTheme.BUTTON,
              clicked -> actions.copyText("phone-router token", revealed.get()));
      LinearLayout.LayoutParams copyParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      copyParams.bottomMargin = AppTheme.dp(getContext(), 8);
      page.addView(copy, copyParams);
      Button dismiss =
          AppTheme.button(
              getContext(),
              getContext().getString(R.string.action_dismiss_token),
              AppTheme.BUTTON,
              clicked -> {
                scroll.scrollTo(0, 0);
                actions.dismissReveal();
                navigation.showDetail(name);
                renderDetail(name, lastNow);
              });
      page.addView(
          dismiss,
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    } else {
      TextView note =
          AppTheme.body(
              getContext(),
              "This reveal is no longer available \u2014 plaintext tokens are shown once at"
                  + " creation.");
      note.setPadding(0, AppTheme.dp(getContext(), 4), 0, AppTheme.dp(getContext(), 8));
      page.addView(note);
      Button continueButton =
          AppTheme.button(
              getContext(),
              "Continue to gadget",
              AppTheme.BUTTON,
              clicked -> {
                scroll.scrollTo(0, 0);
                actions.dismissReveal();
                navigation.showDetail(name);
                renderDetail(name, lastNow);
              });
      page.addView(
          continueButton,
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }
  }

  private Spinner createProviderSpinner() {
    Spinner spinner = new Spinner(getContext());
    Provider[] providers = Provider.values();
    String[] labels = new String[providers.length];
    for (int index = 0; index < providers.length; index++) {
      labels[index] = providers[index].wireValue();
    }
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(getContext(), android.R.layout.simple_spinner_item, labels);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    spinner.setAdapter(adapter);
    spinner.setBackground(
        AppTheme.rounded(getContext(), AppTheme.SURFACE_ALT, AppTheme.SURFACE_BORDER, 10));
    spinner.setMinimumHeight(AppTheme.dp(getContext(), 44));
    return spinner;
  }

  private void addInfoRow(LinearLayout card, String label, String value) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, AppTheme.dp(getContext(), 6), 0, AppTheme.dp(getContext(), 6));
    row.addView(AppTheme.text(getContext(), label, 12f, AppTheme.TEXT_MUTED, false));
    TextView valueView = AppTheme.text(getContext(), value, 13f, AppTheme.TEXT_PRIMARY, false);
    valueView.setGravity(Gravity.END);
    LinearLayout.LayoutParams valueParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    valueParams.leftMargin = AppTheme.dp(getContext(), 12);
    row.addView(valueView, valueParams);
    card.addView(row);
  }

  private static int stateColor(GadgetConnectionState state) {
    return switch (state) {
      case CONNECTED -> AppTheme.GREEN;
      case OFFLINE -> AppTheme.TEXT_MUTED;
      case REVOKED -> AppTheme.RED;
    };
  }

  private void showMessage(String message) {
    if (message == null || message.isBlank()) {
      return;
    }
    Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
  }
}
