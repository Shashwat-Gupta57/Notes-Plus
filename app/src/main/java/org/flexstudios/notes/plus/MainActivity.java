package org.flexstudios.notes.plus;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * The notes app: a grid of cards, filters by type, search, and the "New" sheet.
 *
 * Also the front door of two hidden spaces: a long swipe on the grid, held for two seconds,
 * opens a lock screen (see {@link #setupSecretGesture}): to the left for one, to the right for
 * the other. Both directions belong to the gesture, so there is no swipe-to-delete; notes are
 * deleted from their options or their editor.
 */
public class MainActivity extends AppCompatActivity {
    /** Sent by a vault screen whose auto-lock expired: show the lock again on top of the notes. */
    public static final String EXTRA_RELOCK = "relock";

    private NoteAdapter adapter;
    private AppDatabase database;
    private LinearLayout emptyState;
    private TextView emptyText;
    private final ExecutorService executor = AppDatabase.IO;

    /** The notes have been shown once. */
    private boolean drawn;
    private List<NoteEntity> allNotes = new ArrayList<>();
    /** Hidden notes: shown only after the grid is pulled down at the top and held, until the app is left. */
    private List<NoteEntity> hiddenNotes = new ArrayList<>();
    private boolean showingHidden;
    /** The bin (inside the hidden view: the hidden notes' own), until Back or the up arrow. */
    private boolean showingBin;
    private List<NoteEntity> binNotes = new ArrayList<>();
    /** Back from the hidden notes goes to the notes, not out of the app. */
    private final androidx.activity.OnBackPressedCallback backFromHidden = new androidx.activity.OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            if (showingBin) leaveBin();
            else leaveHidden();
        }
    };
    private float pullStartY = -1;
    private Runnable pullRunnable;
    private String filterType;
    /** The "Shared with me" filter: notes sent to me by others. */
    private static final String SHARED = "SHARED";
    /** The archive: notes put away, shown nowhere else. */
    private static final String ARCHIVED = "ARCHIVED";
    private static final String TEMPLATES = "TEMPLATES";
    /** A folder's filter: this prefix and its name. */
    private static final String FOLDER = "F:";
    /** The folders the chips show now, to rebuild them only when that changes. */
    private List<String> shownFolders;
    private boolean shownTemplates;
    private ImportExport importExport;
    private String query = "";
    /** Searching (the search box is open): every note, narrowed by these, and the chips become them. */
    private boolean searching;
    private Search.Filters searchFilters = new Search.Filters();

    private final Handler secretHandler = new Handler(Looper.getMainLooper());
    private Runnable secretRunnable;
    private boolean isSecretTriggering = false;
    private float initialTouchX, initialTouchY;
    private boolean secretToRight;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        AppTheme.apply(this); // Before the first screen draws: the chosen look.
        super.onCreate(savedInstanceState);
        importExport = new ImportExport(this);
        getOnBackPressedDispatcher().addCallback(this, backFromHidden);

        if (!SecurityHelper.isSetupDone(this)) {
            startActivity(new Intent(this, SetupLockActivity.class));
            finish();
            return;
        }

        setContentView(R.layout.activity_main);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        // "Syncing…" under the title while notes come in from the account.
        NoteSync.SYNCING.observe(this, on -> {
            if (getSupportActionBar() != null) {
                getSupportActionBar().setSubtitle(Boolean.TRUE.equals(on) && Account.uid() != null ? "Syncing…" : null);
            }
            String problem = Boolean.TRUE.equals(on) || driveErrorShown ? null : NoteSync.driveError(this);
            if (problem != null) {
                driveErrorShown = true; // Once per run; the Account screen keeps saying it.
                Snackbar.make(findViewById(R.id.recyclerViewNotes), problem + ": pictures and recordings aren't syncing", 10_000)
                        .setAction("Fix", v -> startActivity(new Intent(this, AccountActivity.class)
                                .putExtra(SettingsPages.EXTRA_PAGE, R.id.pageSync))).show();
            }
        });

        emptyState = findViewById(R.id.emptyStateNotes);
        emptyText = findViewById(R.id.emptyStateText);
        RecyclerView recyclerView = findViewById(R.id.recyclerViewNotes);
        StaggeredGridLayoutManager grid = new StaggeredGridLayoutManager(
                getResources().getConfiguration().screenWidthDp >= 600 ? 3 : 2, StaggeredGridLayoutManager.VERTICAL);
        grid.setGapStrategy(StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS);
        recyclerView.setLayoutManager(grid);
        recyclerView.setItemViewCacheSize(12);
        recyclerView.getRecycledViewPool().setMaxRecycledViews(NoteAdapter.VIEW_NOTE, 16);

        adapter = new NoteAdapter();
        recyclerView.setAdapter(adapter);
        adapter.setListener(new NoteAdapter.Listener() {
            @Override
            public void onOpen(NoteEntity note) {
                if (showingBin) showNoteOptions(note);
                else openWhenSafe(note);
            }

            @Override
            public void onOptions(NoteEntity note) {
                showNoteOptions(note);
            }

            @Override
            public void onFolder(String name) {
                filterType = FOLDER + name;
                shownFolders = null;
                buildFilterChips();
                applyFilter();
            }

            @Override
            public void onFolderOptions(String name) {
                NoteFolders.manage(MainActivity.this, name, () -> {
                    shownFolders = null;
                    buildFilterChips();
                    applyFilter();
                });
            }
        });

        database = AppDatabase.getInstance(this);
        database.noteDao().getAllNotes().observe(this, notes -> {
            List<NoteEntity> shown = new ArrayList<>(), hidden = new ArrayList<>();
            for (NoteEntity n : notes) (n.isHidden() ? hidden : shown).add(n);
            allNotes = shown;
            hiddenNotes = hidden;
            buildFilterChips();
            applyFilter();
            if (!drawn) {
                drawn = true;
                recyclerView.post(() -> {
                    reportFullyDrawn(); // The notes are on screen: what a start is measured by.
                    afterNotes(savedInstanceState == null);
                });
            }
        });
        database.noteDao().getBin().observe(this, notes -> {
            binNotes = notes;
            if (showingBin) applyFilter();
        });
        ExtendedFloatingActionButton fab = findViewById(R.id.fabAddNote);
        fab.setOnClickListener(v -> showNewSheet());
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy > 8) fab.shrink();
                else if (dy < -8) fab.extend();
            }
        });

        setupSecretGesture(recyclerView);

        handleRelock(getIntent());
    }

    /** What can wait until the notes are shown: the account, the bin, syncs and updates. */
    private void afterNotes(boolean freshStart) {
        executor.execute(() -> Bin.sweepAtStart(getApplicationContext()));
        Account.init(this);
        if (getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) NoteSync.startLive(this);
        if (freshStart) {
            SyncWorker.syncOnStart(this);
            Updater.checkOnStartup(this);
        }
    }

    // ================================================================ content

    private void applyFilter() {
        if (showingHidden || showingBin) {
            // Only the hidden ones, newest first; search still narrows them.
            List<NoteEntity> hidden = new ArrayList<>();
            String q = query.toLowerCase(Locale.getDefault());
            for (NoteEntity n : showingBin ? binNotes : hiddenNotes) {
                if (showingBin && n.isHidden() != showingHidden) continue; // Hidden notes' bin is only in the hidden view.
                String hay = ((n.getTitle() == null ? "" : n.getTitle()) + "\n" + (n.getContent() == null ? "" : n.getContent())).toLowerCase(Locale.getDefault());
                if (q.isEmpty() || hay.contains(q)) hidden.add(n);
            }
            adapter.submit(hidden, new java.util.LinkedHashMap<>());
            emptyState.setVisibility(hidden.isEmpty() ? View.VISIBLE : View.GONE);
            emptyText.setText(!showingBin ? "No hidden notes. Hide a note from its options to keep it here."
                    : Bin.on(this) ? "The bin is empty. Deleted notes stay here for " + Bin.describe(Bin.days(this)) + "."
                    : "The bin is off. Turn it on under ⋮, Keep deleted notes for…");
            return;
        }
        if (searching && (!query.isEmpty() || searchFilters.any())) {
            // Every note (archived and templates too), best first, with the words marked on the cards.
            List<NoteEntity> found = Search.run(allNotes, query, searchFilters);
            adapter.setSearch(Search.terms(query));
            adapter.submit(found, new java.util.LinkedHashMap<>());
            emptyState.setVisibility(found.isEmpty() ? View.VISIBLE : View.GONE);
            emptyText.setText(query.isEmpty() ? "No notes like that" : "Nothing matches “" + query + "”");
            return;
        }
        adapter.setSearch(new ArrayList<>());
        List<NoteEntity> shown = new ArrayList<>();
        String q = query.toLowerCase(Locale.getDefault());
        String folder = filterType != null && filterType.startsWith(FOLDER) ? filterType.substring(FOLDER.length()) : null;
        for (NoteEntity n : allNotes) {
            if (TEMPLATES.equals(filterType) || n.isTemplate()) {
                if (!TEMPLATES.equals(filterType) || !n.isTemplate()) continue; // Templates: only there.
            } else if (ARCHIVED.equals(filterType)) {
                if (!n.isArchived()) continue;
            } else if (n.isArchived()) {
                continue; // Put away: only under Archived.
            } else if (folder != null) {
                if (!folder.equals(n.getFolder())) continue;
            } else if (SHARED.equals(filterType) ? !(n.isReceived() || n.getGroupId() != null) : filterType != null && !filterType.equals(n.getType())) {
                continue;
            }
            if (!q.isEmpty()) {
                String hay = ((n.getTitle() == null ? "" : n.getTitle()) + "\n"
                        + (n.getContent() == null ? "" : n.getContent())).toLowerCase(Locale.getDefault());
                if (!hay.contains(q)) continue;
            }
            shown.add(n);
        }
        // All, not searching: a folder's notes are one tile (opening the folder), before the rest.
        java.util.Map<String, List<NoteEntity>> byFolder = new java.util.LinkedHashMap<>();
        if (filterType == null && q.isEmpty()) {
            for (String f : NoteFolders.all(this, allNotes)) byFolder.put(f, new ArrayList<>());
            List<NoteEntity> loose = new ArrayList<>();
            for (NoteEntity n : shown) {
                List<NoteEntity> in = n.getFolder() == null ? null : byFolder.get(n.getFolder());
                if (in != null) in.add(n);
                else loose.add(n);
            }
            shown = loose;
        }
        adapter.submit(shown, byFolder);
        emptyState.setVisibility(shown.isEmpty() && byFolder.isEmpty() ? View.VISIBLE : View.GONE);
        emptyText.setText(!q.isEmpty() ? "Nothing matches “" + query + "”"
                : SHARED.equals(filterType) ? "Nothing shared with you yet. When someone shares or sends you a note, it shows up here."
                : ARCHIVED.equals(filterType) ? "Nothing archived. Archive a note from its options to put it away here."
                : TEMPLATES.equals(filterType) ? "No templates yet. Save a note as a template from its options."
                : folder != null ? "Nothing in “" + folder + "” yet. Move notes here from their options."
                : filterType != null ? "No " + NoteData.kind(filterType).plural.toLowerCase(Locale.getDefault()) + " yet"
                : "No notes yet. Tap New to start.");
    }

    /** All, the folders (long press: rename or remove), Shared with me, Archived, the types, and "New folder". */
    private void buildFilterChips() {
        if (searching) {
            buildSearchChips();
            return;
        }
        List<String> folders = NoteFolders.all(this, allNotes);
        boolean templates = !Templates.of(allNotes).isEmpty();
        if (folders.equals(shownFolders) && templates == shownTemplates) return;
        shownFolders = folders;
        shownTemplates = templates;
        if (TEMPLATES.equals(filterType) && !templates) filterType = null; // The last one went.
        if (filterType != null && filterType.startsWith(FOLDER) && !folders.contains(filterType.substring(FOLDER.length()))) {
            filterType = null; // Its folder went (renamed or removed).
        }
        ChipGroup chips = findViewById(R.id.filterChips);
        chips.removeAllViews();
        addChip(chips, "All", null, filterType == null);
        for (String f : folders) addChip(chips, f, FOLDER + f, (FOLDER + f).equals(filterType));
        addChip(chips, "Shared with me", SHARED, SHARED.equals(filterType));
        if (templates) addChip(chips, "Templates", TEMPLATES, TEMPLATES.equals(filterType));
        addChip(chips, "Archived", ARCHIVED, ARCHIVED.equals(filterType));
        for (NoteData.Kind kind : NoteData.KINDS) addChip(chips, kind.plural, kind.type, kind.type.equals(filterType));
        Chip add = new Chip(this);
        add.setText("New folder");
        add.setChipIconResource(R.drawable.ic_add);
        add.setChipIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_secondary)));
        add.setChipIconVisible(true);
        add.setCheckable(false);
        add.setChipBackgroundColor(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.app_surface)));
        add.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        add.setChipStrokeWidth(0);
        add.setOnClickListener(v -> NoteFolders.create(this, name -> {
            filterType = FOLDER + name;
            shownFolders = null;
            buildFilterChips();
            applyFilter();
        }));
        chips.addView(add);
    }

    /** While searching, the chips narrow the search: type, colour, folder, pictures, dates. */
    private void buildSearchChips() {
        ChipGroup chips = findViewById(R.id.filterChips);
        chips.removeAllViews();
        Search.Filters f = searchFilters;
        searchChip(chips, f.type == null ? "Any type" : NoteData.kind(f.type).plural, f.type != null, R.drawable.ic_note_text, () -> {
            String[] names = new String[NoteData.KINDS.length + 1];
            names[0] = "Any type";
            for (int i = 0; i < NoteData.KINDS.length; i++) names[i + 1] = NoteData.KINDS[i].plural;
            pick("Type", names, which -> f.type = which == 0 ? null : NoteData.KINDS[which - 1].type);
        });
        searchChip(chips, f.color < 0 ? "Any colour" : f.color == 0 ? "No colour" : NoteData.COLOR_NAMES[f.color], f.color >= 0, R.drawable.ic_palette, () -> {
            String[] names = new String[NoteData.COLOR_NAMES.length + 1];
            names[0] = "Any colour";
            names[1] = "No colour";
            for (int i = 1; i < NoteData.COLOR_NAMES.length; i++) names[i + 1] = NoteData.COLOR_NAMES[i];
            pick("Colour", names, which -> f.color = which - 1);
        });
        List<String> folders = NoteFolders.all(this, allNotes);
        searchChip(chips, f.folder == null ? "Any folder" : f.folder.isEmpty() ? "No folder" : f.folder, f.folder != null, R.drawable.ic_folder, () -> {
            String[] names = new String[folders.size() + 2];
            names[0] = "Any folder";
            names[1] = "No folder";
            for (int i = 0; i < folders.size(); i++) names[i + 2] = folders.get(i);
            pick("Folder", names, which -> f.folder = which == 0 ? null : which == 1 ? "" : folders.get(which - 2));
        });
        searchChip(chips, "Has pictures", f.pictures, R.drawable.ic_photo, () -> {
            f.pictures = !f.pictures;
            buildSearchChips();
            applyFilter();
        });
        searchChip(chips, "Has dates", f.dates, R.drawable.ic_clock, () -> {
            f.dates = !f.dates;
            buildSearchChips();
            applyFilter();
        });
    }

    private void searchChip(ChipGroup group, String label, boolean on, int icon, Runnable onClick) {
        Chip chip = new Chip(this);
        chip.setText(label);
        chip.setCheckable(true);
        chip.setCheckedIconVisible(false);
        chip.setChecked(on);
        chip.setChipIconResource(icon);
        chip.setChipIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, on ? R.color.black : R.color.text_secondary)));
        chip.setChipIconVisible(true);
        chip.setChipBackgroundColor(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ContextCompat.getColor(this, R.color.brand_yellow), ContextCompat.getColor(this, R.color.app_surface)}));
        chip.setTextColor(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ContextCompat.getColor(this, R.color.black), ContextCompat.getColor(this, R.color.text_primary)}));
        chip.setChipStrokeWidth(0);
        chip.setOnClickListener(v -> {
            chip.setChecked(on); // What it shows comes from the filters, set by the choice.
            onClick.run();
        });
        group.addView(chip);
    }

    private void pick(String title, String[] names, java.util.function.IntConsumer chose) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setItems(names, (d, which) -> {
                    chose.accept(which);
                    buildSearchChips();
                    applyFilter();
                })
                .show();
    }

    private void addChip(ChipGroup group, String label, String type, boolean checked) {
        Chip chip = new Chip(this);
        chip.setText(label);
        chip.setCheckable(true);
        chip.setCheckedIconVisible(false);
        chip.setChecked(checked);
        chip.setChipBackgroundColor(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ContextCompat.getColor(this, R.color.brand_yellow), ContextCompat.getColor(this, R.color.app_surface)}));
        chip.setTextColor(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ContextCompat.getColor(this, R.color.black), ContextCompat.getColor(this, R.color.text_primary)}));
        chip.setChipStrokeWidth(0);
        if (SHARED.equals(type)) {
            chip.setChipIconResource(R.drawable.ic_person);
            chip.setChipIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.tile_teal)));
            chip.setChipIconVisible(true);
        } else if (TEMPLATES.equals(type)) {
            chip.setChipIconResource(R.drawable.ic_template);
            chip.setChipIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.tile_purple)));
            chip.setChipIconVisible(true);
        } else if (ARCHIVED.equals(type)) {
            chip.setChipIconResource(R.drawable.ic_archive);
            chip.setChipIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_secondary)));
            chip.setChipIconVisible(true);
        } else if (type != null && type.startsWith(FOLDER)) {
            chip.setChipIconResource(R.drawable.ic_folder);
            chip.setChipIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.brand_yellow)));
            chip.setChipIconVisible(true);
            String name = type.substring(FOLDER.length());
            chip.setOnLongClickListener(v -> {
                NoteFolders.manage(this, name, () -> {
                    shownFolders = null;
                    buildFilterChips();
                    applyFilter();
                });
                return true;
            });
        } else if (type != null) {
            chip.setChipIconResource(NoteData.kind(type).icon);
            chip.setChipIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, NoteData.kind(type).accent)));
            chip.setChipIconVisible(true);
        }
        chip.setOnClickListener(v -> {
            filterType = type;
            applyFilter();
        });
        group.addView(chip);
    }

    // ================================================================ actions

    /** The "New" sheet: one tile per note type. */
    private void showNewSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.sheet_new_note, null);
        ViewGroup grid = view.findViewById(R.id.newNoteGrid);
        for (NoteData.Kind kind : NoteData.KINDS) {
            View tile = LayoutInflater.from(this).inflate(R.layout.item_new_note, grid, false);
            ImageView icon = tile.findViewById(R.id.newIcon);
            icon.setImageResource(kind.icon);
            icon.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(this, kind.accent)));
            ((TextView) tile.findViewById(R.id.newLabel)).setText(kind.label);
            ((TextView) tile.findViewById(R.id.newDescription)).setText(kind.description);
            tile.setOnClickListener(v -> {
                sheet.dismiss();
                startActivity(NoteData.editor(this, kind.type, -1));
            });
            grid.addView(tile);
        }
        // From a template: one row each, under the types.
        List<NoteEntity> templates = Templates.of(allNotes);
        TextView heading = new TextView(this);
        heading.setText("From a template");
        heading.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        heading.setTextSize(13);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        heading.setPadding(pad, pad / 2, pad, pad / 4);
        grid.addView(heading);
        if (templates.isEmpty()) {
            // Always here, so templates can be found: how to make the first one.
            TextView how = new TextView(this);
            how.setText("No templates yet. Open a note, list, journal or mind map and choose “Save as template…” from its ⋮ menu (or long-press its card).");
            how.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
            how.setTextSize(13);
            how.setPadding(pad, 0, pad, pad / 2);
            grid.addView(how);
        } else {
            for (NoteEntity t : templates) {
                NoteData.Kind kind = NoteData.kind(t.getType());
                View tile = LayoutInflater.from(this).inflate(R.layout.item_new_note, grid, false);
                ImageView icon = tile.findViewById(R.id.newIcon);
                icon.setImageResource(R.drawable.ic_template);
                icon.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(this, kind.accent)));
                ((TextView) tile.findViewById(R.id.newLabel)).setText(Templates.name(t));
                ((TextView) tile.findViewById(R.id.newDescription)).setText(kind.label + " template");
                tile.setOnClickListener(v -> {
                    sheet.dismiss();
                    newFromTemplate(t);
                });
                grid.addView(tile);
            }
        }
        sheet.setContentView(view);
        sheet.show();
    }

    /**
     * "Add a widget…": the "New" buttons, or one list to tick, placed by the launcher after its own
     * confirmation (some launchers' widget pickers don't list other apps' widgets).
     */
    private void chooseWidget() {
        List<NoteEntity> lists = new ArrayList<>();
        for (NoteEntity n : allNotes) {
            if (NoteData.LIST.equals(n.getType()) && !n.isHidden() && !n.isTemplate() && !n.isArchived()
                    && !NoteLock.isLocked(n.getData())) lists.add(n);
        }
        Runnable cant = () -> Toast.makeText(this, "Your home screen doesn't allow this. Long-press it, choose Widgets, then Notes+.",
                Toast.LENGTH_LONG).show();
        String[] options = {"New note buttons", "A list to tick…"};
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Add a widget")
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        if (!NewNoteWidget.pin(this)) cant.run();
                        return;
                    }
                    if (lists.isEmpty()) {
                        Toast.makeText(this, "Make a list first", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String[] names = new String[lists.size()];
                    for (int i = 0; i < names.length; i++) {
                        String t = lists.get(i).getTitle();
                        names[i] = t == null || t.trim().isEmpty() ? "Untitled list" : t.trim();
                    }
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                            .setTitle("Which list?")
                            .setItems(names, (d2, i) -> {
                                if (!ChecklistWidget.pin(this, lists.get(i).getUuid())) cant.run();
                            })
                            .show();
                })
                .show();
    }

    private void showNoteOptions(NoteEntity note) {
        String title = note.getTitle() == null || note.getTitle().isEmpty()
                ? NoteData.kind(note.getType()).label : note.getTitle();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (note.getTrashed() > 0) {
            int left = Bin.left(note.getTrashed(), Bin.days(this), System.currentTimeMillis());
            new MaterialAlertDialogBuilder(this)
                    .setTitle(title)
                    .setItems(new String[]{"Restore", "Delete forever"}, (d, which) -> {
                        if (which == 1) {
                            deleteForever(java.util.Collections.singletonList(note), "Delete this note forever?");
                            return;
                        }
                        executor.execute(() -> Bin.restore(getApplicationContext(), note));
                        Toast.makeText(this, note.isHidden() ? "Back with your hidden notes" : "Back with your notes", Toast.LENGTH_SHORT).show();
                    })
                    .setNeutralButton(left == 1 ? "1 day left" : left + " days left", null)
                    .show();
            return;
        }
        if (showingHidden || note.isHidden()) {
            // A hidden note: open it, or bring it back. Nothing else, so nothing about it shows elsewhere.
            labels.add("Unhide");
            actions.add(() -> {
                executor.execute(() -> HiddenNotes.set(getApplicationContext(), note, false));
                Toast.makeText(this, "Back with your notes", Toast.LENGTH_SHORT).show();
            });
            labels.add("Delete");
            actions.add(() -> deleteWithUndo(note));
            new MaterialAlertDialogBuilder(this)
                    .setTitle(title)
                    .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                    .show();
            return;
        }
        if (note.isTemplate()) {
            // A template: start a note from it, or look after it. Nothing to file, send or share.
            labels.add("New note from this");
            actions.add(() -> newFromTemplate(note));
            labels.add("Rename");
            actions.add(() -> Prompts.text(this, "Rename template", null, "Name", Templates.name(note), Prompts.TEXT, "Rename",
                    name -> executor.execute(() -> database.noteDao().saveContent(note.getId(), name.trim(), note.getContent(),
                            note.getData(), note.getColor(), false, System.currentTimeMillis())), null));
            labels.add("Colour");
            actions.add(() -> pickColor(note));
            labels.add("Delete");
            actions.add(() -> deleteWithUndo(note));
            new MaterialAlertDialogBuilder(this)
                    .setTitle(Templates.name(note))
                    .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                    .show();
            return;
        }
        labels.add(note.isPinned() ? "Unpin" : "Pin to top");
        actions.add(() -> executor.execute(() -> database.noteDao().setPinned(note.getId(), !note.isPinned())));
        labels.add("Colour");
        actions.add(() -> pickColor(note));
        labels.add("Move to folder…");
        actions.add(() -> NoteFolders.move(this, note, NoteFolders.all(this, allNotes)));
        labels.add(note.isArchived() ? "Unarchive" : "Archive");
        actions.add(() -> NoteFolders.setArchived(this, note, !note.isArchived()));
        labels.add("Hide");
        actions.add(() -> {
            executor.execute(() -> HiddenNotes.set(getApplicationContext(), note, true));
            Toast.makeText(this, "Hidden. Pull your notes down at the top and hold to see hidden notes.", Toast.LENGTH_LONG).show();
        });
        labels.add("Duplicate");
        actions.add(() -> duplicateNote(note));
        if (Templates.canSave(note)) {
            labels.add("Save as template…");
            actions.add(() -> Prompts.text(this, "Save as template",
                    "A copy of this note that new notes can start from, under New. Ticks, one-off dates and pictures are left out.",
                    "Template name", title, Prompts.TEXT, "Save", name -> executor.execute(() -> {
                        Templates.saveAs(this, note, name.trim().isEmpty() ? title : name);
                        runOnUiThread(() -> Toast.makeText(this,
                                "Saved as a template. Find it under New or the Templates filter.", Toast.LENGTH_LONG).show());
                    }), null));
        }
        if (note.isReceived()) {
            // Someone else's note: mine to pin, colour, file, copy or put away, not to change.
            labels.add("Save a copy");
            actions.add(() -> executor.execute(() -> {
                SentNotes.saveCopy(this, note);
                runOnUiThread(() -> Toast.makeText(this, "Saved as your own note", Toast.LENGTH_SHORT).show());
            }));
            labels.add("Remove");
            actions.add(() -> SentNotes.confirmRemove(this, note, () -> {}));
        } else {
            if (Account.uid() != null && note.getGroupId() == null) {
                int sent = SentNotes.count(note.getSentTo());
                labels.add(sent > 0 ? "Sent to " + sent + "…" : "Send to people…");
                actions.add(() -> SentNotes.showSheet(this, note.getId(), () -> {}));
            }
            if (Account.uid() != null && !NoteData.AUDIO.equals(note.getType())) {
                labels.add(note.getGroupId() != null ? "Invite link…" : "Share link…");
                actions.add(() -> {
                    if (note.getGroupId() != null) ShareLinks.inviteSheet(this, note);
                    else ShareLinks.sheet(this, note.getId());
                });
            }
            labels.add("Delete");
            actions.add(() -> deleteWithUndo(note));
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    /** A new note from a template, opened straight away. */
    private void newFromTemplate(NoteEntity template) {
        executor.execute(() -> {
            int id = Templates.newFrom(this, template);
            runOnUiThread(() -> startActivity(NoteData.editor(this, template.getType(), id)));
        });
    }

    private void duplicateNote(NoteEntity note) {
        executor.execute(() -> {
            String title = (note.getTitle() == null || note.getTitle().isEmpty())
                    ? NoteData.kind(note.getType()).label + " (Copy)"
                    : note.getTitle() + " (Copy)";
            NoteEntity copy = new NoteEntity(title, note.getContent(), System.currentTimeMillis());
            copy.setType(note.getType());
            copy.setData(note.getData());
            copy.setColor(note.getColor());
            copy.setPinned(false);
            copy.setFolder(note.getFolder());
            copy.setAccount(Account.uid());
            copy.setRev(0);
            copy.setDirty(true);
            long newId = database.noteDao().insert(copy);
            copy.setId((int) newId);
            java.io.File srcDir = NoteData.dir(this, note.getId());
            java.io.File dstDir = NoteData.dir(this, (int) newId);
            if (srcDir.exists() && srcDir.isDirectory()) {
                dstDir.mkdirs();
                java.io.File[] files = srcDir.listFiles();
                if (files != null) {
                    for (java.io.File f : files) {
                        try (java.io.InputStream in = new java.io.FileInputStream(f);
                             java.io.OutputStream out = new java.io.FileOutputStream(new java.io.File(dstDir, f.getName()))) {
                            byte[] buf = new byte[8192];
                            int len;
                            while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
                        } catch (Exception ignored) {}
                    }
                }
            }
            runOnUiThread(() -> {
                android.widget.Toast.makeText(this, "Note duplicated", android.widget.Toast.LENGTH_SHORT).show();
                NoteSync.schedule(this);
            });
        });
    }

    private void pickColor(NoteEntity note) {
        String[] names = NoteData.COLOR_NAMES;
        new MaterialAlertDialogBuilder(this)
                .setTitle("Colour")
                .setSingleChoiceItems(names, note.getColor(), (d, which) -> {
                    executor.execute(() -> database.noteDao().setColor(note.getId(), which));
                    d.dismiss();
                })
                .show();
    }

    /**
     * Hidden now; its files go, and the account hears of it, only once Undo has expired.
     */
    private void deleteWithUndo(NoteEntity note) {
        if (Bin.on(this) && Bin.takes(note)) {
            Context app = getApplicationContext();
            executor.execute(() -> Bin.put(app, note));
            Snackbar.make(findViewById(R.id.recyclerViewNotes), "Moved to the bin", Snackbar.LENGTH_LONG)
                    .setAction("Undo", v -> executor.execute(() -> Bin.restore(app, note)))
                    .show();
            return;
        }
        // Held back from sync while Undo is on screen, so a quick sync can't make it final.
        NoteSync.OPEN.add(note.getId());
        executor.execute(() -> database.noteDao().setDeleted(note.getId(), true));
        Snackbar.make(findViewById(R.id.recyclerViewNotes), "Note deleted", Snackbar.LENGTH_LONG)
                .setAction("Undo", v -> executor.execute(() -> database.noteDao().setDeleted(note.getId(), false)))
                .addCallback(new Snackbar.Callback() {
                    @Override
                    public void onDismissed(Snackbar bar, int event) {
                        NoteSync.OPEN.remove(note.getId());
                        if (event != DISMISS_EVENT_ACTION) NoteSync.forget(getApplicationContext(), note);
                    }
                })
                .show();
    }

    // =================================================================== bin

    private void showBin() {
        showingBin = true;
        backFromHidden.setEnabled(true);
        invalidateOptionsMenu();
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle("Bin");
            getSupportActionBar().setSubtitle(Bin.on(this) ? "Deleted forever after " + Bin.describe(Bin.days(this)) : "Off");
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        ((View) findViewById(R.id.filterChips).getParent()).setVisibility(View.GONE);
        findViewById(R.id.fabAddNote).setVisibility(View.GONE);
        applyFilter();
    }

    private void leaveBin() {
        if (!showingBin) return;
        showingBin = false;
        backFromHidden.setEnabled(showingHidden);
        invalidateOptionsMenu();
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(showingHidden ? "Hidden notes" : "Notes");
            getSupportActionBar().setSubtitle(null);
            getSupportActionBar().setDisplayHomeAsUpEnabled(showingHidden);
        }
        ((View) findViewById(R.id.filterChips).getParent()).setVisibility(showingHidden ? View.GONE : View.VISIBLE);
        findViewById(R.id.fabAddNote).setVisibility(View.VISIBLE);
        applyFilter();
    }

    private void deleteForever(List<NoteEntity> notes, String question) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(question)
                .setMessage("It can't be undone.")
                .setPositiveButton("Delete forever", (d, w) -> executor.execute(() -> {
                    for (NoteEntity n : notes) Bin.remove(getApplicationContext(), n);
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void emptyBin() {
        List<NoteEntity> gone = new ArrayList<>();
        for (NoteEntity n : binNotes) if (n.isHidden() == showingHidden) gone.add(n);
        if (gone.isEmpty()) Toast.makeText(this, "The bin is empty", Toast.LENGTH_SHORT).show();
        else deleteForever(gone, gone.size() == 1 ? "Delete 1 note forever?" : "Delete " + gone.size() + " notes forever?");
    }

    /** How long deleted notes are kept, on every device of the account; off deletes what's in the bin. */
    private void chooseBinDays() {
        int at = -1;
        for (int i = 0; i < Bin.DAYS.length; i++) if (Bin.DAYS[i] == Bin.days(this)) at = i;
        new MaterialAlertDialogBuilder(this)
                .setTitle("Keep deleted notes for")
                .setSingleChoiceItems(Bin.LABELS, at, (d, which) -> {
                    d.dismiss();
                    int days = Bin.DAYS[which], going = 0;
                    if (days == Bin.days(this)) return;
                    long now = System.currentTimeMillis();
                    for (NoteEntity n : binNotes) if (Bin.expired(n.getTrashed(), days, now)) going++;
                    Runnable set = () -> executor.execute(() -> {
                        Bin.setDays(getApplicationContext(), days);
                        runOnUiThread(() -> {
                            if (showingBin) showBin(); // Its subtitle.
                        });
                    });
                    if (going == 0) {
                        set.run();
                        return;
                    }
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(days == 0 ? "Turn the bin off?" : "Keep them for " + Bin.describe(days) + "?")
                            .setMessage((going == 1 ? "1 note" : going + " notes") + " in the bin will be deleted forever, on all your devices.")
                            .setPositiveButton("Delete forever", (x, w) -> set.run())
                            .setNegativeButton("Cancel", null)
                            .show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ================================================================== menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.notes_menu, menu);
        MenuItem search = menu.findItem(R.id.action_search);
        SearchView view = (SearchView) search.getActionView();
        search.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
            @Override
            public boolean onMenuItemActionExpand(@NonNull MenuItem item) {
                searching = true;
                buildSearchChips();
                applyFilter();
                return true;
            }

            @Override
            public boolean onMenuItemActionCollapse(@NonNull MenuItem item) {
                searching = false;
                searchFilters = new Search.Filters();
                query = "";
                shownFolders = null;
                buildFilterChips();
                applyFilter();
                return true;
            }
        });
        if (view != null) {
            view.setQueryHint("Search notes");
            view.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
                @Override
                public boolean onQueryTextSubmit(String q) {
                    return false;
                }

                @Override
                public boolean onQueryTextChange(String q) {
                    query = q == null ? "" : q.trim();
                    applyFilter();
                    return true;
                }
            });
        }
        MenuItem hiddenLock = menu.findItem(R.id.action_hidden_lock);
        if (hiddenLock != null) hiddenLock.setVisible(showingHidden && !showingBin); // Only ever inside the hidden view.
        menu.findItem(R.id.action_bin).setVisible(!showingBin);
        menu.findItem(R.id.action_bin_empty).setVisible(showingBin);
        menu.findItem(R.id.action_bin_days).setVisible(showingBin);
        for (int id : new int[]{R.id.action_account, R.id.action_widgets, R.id.action_import, R.id.action_export}) {
            menu.findItem(id).setVisible(!showingBin);
        }
        MenuItem account = menu.findItem(R.id.action_account);
        if (account != null) {
            androidx.core.view.MenuItemCompat.setIconTintList(account, ColorStateList.valueOf(
                    ContextCompat.getColor(this, Account.user() != null ? R.color.brand_yellow : R.color.text_primary)));
            showAccountPhoto(account);
        }
        return true;
    }

    /** Signed in: the account's photo (the custom one, else Google's) in place of the person icon. */
    private void showAccountPhoto(MenuItem item) {
        com.google.firebase.auth.FirebaseUser user = Account.user();
        if (user == null) return;
        float density = getResources().getDisplayMetrics().density;
        ImageView photo = new ImageView(this);
        int size = Math.round(32 * density), pad = Math.round(12 * density);
        photo.setLayoutParams(new ViewGroup.LayoutParams(size + pad * 2, size));
        photo.setPadding(pad, 0, pad, 0);
        photo.setContentDescription("Account");
        photo.setOnClickListener(v -> startActivity(new Intent(this, AccountActivity.class)));
        String google = user.getPhotoUrl() == null ? null
                : "{\"url\":" + org.json.JSONObject.quote(user.getPhotoUrl().toString()) + "}";
        Account.loadPhoto(json -> {
            if (isDestroyed()) return;
            String shown = json != null ? json : google;
            if (shown == null) return; // No photo anywhere: the icon stays.
            item.setActionView(photo);
            ChatMedia.loadAvatar(this, photo, shown, () -> item.setActionView(null));
        });
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home && showingBin) {
            leaveBin();
            return true;
        }
        if (item.getItemId() == android.R.id.home && showingHidden) {
            leaveHidden();
            return true;
        }
        if (item.getItemId() == R.id.action_bin) {
            showBin();
            return true;
        }
        if (item.getItemId() == R.id.action_bin_empty) {
            emptyBin();
            return true;
        }
        if (item.getItemId() == R.id.action_bin_days) {
            chooseBinDays();
            return true;
        }
        if (item.getItemId() == R.id.action_account) {
            startActivity(new Intent(this, AccountActivity.class));
            return true;
        }
        if (item.getItemId() == R.id.action_hidden_lock) {
            chooseHiddenLock("Change lock", null);
            return true;
        }
        if (item.getItemId() == R.id.action_widgets) {
            chooseWidget();
            return true;
        }
        if (item.getItemId() == R.id.action_import) {
            importExport.chooseImport();
            return true;
        }
        if (item.getItemId() == R.id.action_export) {
            importExport.chooseExport();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ============================================================= lifecycle

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleRelock(intent);
    }

    /**
     * Opens a note, unless a sync is bringing changes in: then it asks first, because what is
     * typed now can replace what is arriving from the other devices (or leave a conflict copy).
     */
    private void openWhenSafe(NoteEntity note) {
        if (!Boolean.TRUE.equals(NoteSync.SYNCING.getValue()) || Account.uid() == null || note.isReceived()) {
            startActivity(NoteData.editor(this, note.getType(), note.getId()));
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Notes are syncing")
                .setMessage("Changes from your other devices are coming in. Wait a moment so this note is up to date.\n\n"
                        + "Editing it now may overwrite what's arriving, or leave a conflict copy.")
                .setPositiveButton("Wait", null)
                .setNegativeButton("Edit anyway", (d, w) ->
                        startActivity(NoteData.editor(this, note.getType(), note.getId())))
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Updater.onForeground(this);
        Reminders.schedule(this);
        invalidateOptionsMenu();
    }

    private static boolean driveErrorShown;

    /** Live while the grid is on screen: edits from other phones appear as they happen. */
    @Override
    protected void onStart() {
        super.onStart();
        if (drawn) NoteSync.startLive(this); // The first time: afterNotes().
    }

    @Override
    protected void onStop() {
        super.onStop();
        NoteSync.stopLive();
    }

    private void handleRelock(Intent intent) {
        if (intent != null && intent.getBooleanExtra(EXTRA_RELOCK, false)) {
            intent.removeExtra(EXTRA_RELOCK);
            startActivity(new Intent(this, UnlockActivity.class)
                    .putExtra(UnlockActivity.EXTRA_REALM, intent.getStringExtra(UnlockActivity.EXTRA_REALM)));
        }
    }

    // ========================================================= secret gesture

    private void setupSecretGesture(RecyclerView recyclerView) {
        recyclerView.addOnItemTouchListener(new RecyclerView.OnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initialTouchX = event.getX();
                        initialTouchY = event.getY();
                        isSecretTriggering = false;
                        // At the very top, a pull down that's held shows the hidden notes.
                        pullStartY = rv.canScrollVertically(-1) ? -1 : event.getY();
                        break;

                    case MotionEvent.ACTION_MOVE:
                        float dx = initialTouchX - event.getX();
                        float dy = Math.abs(initialTouchY - event.getY());
                        if (pullStartY >= 0) {
                            float pulled = event.getY() - pullStartY, dp = getResources().getDisplayMetrics().density;
                            boolean down = pulled > 110 * dp && Math.abs(event.getX() - initialTouchX) < pulled / 2;
                            if (down && pullRunnable == null && !showingHidden && !showingBin) {
                                pullRunnable = MainActivity.this::askForHidden;
                                secretHandler.postDelayed(pullRunnable, 1200);
                            } else if (!down && pullRunnable != null) {
                                cancelPull();
                            }
                        }

                        if (Math.abs(dx) > 50 && Math.abs(dx) > dy * 2 && !isSecretTriggering) {
                            isSecretTriggering = true;
                            secretToRight = dx < 0;
                            startSecretTimer();
                            return true;
                        }
                        break;

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        cancelSecretTimer();
                        cancelPull();
                        break;
                }
                return isSecretTriggering;
            }

            @Override
            public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                    cancelSecretTimer();
                }
            }

            @Override
            public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {}
        });
    }

    private void cancelPull() {
        if (pullRunnable != null) secretHandler.removeCallbacks(pullRunnable);
        pullRunnable = null;
        pullStartY = -1;
    }

    /** The lock screen in hidden notes' mode: right lock, and they show. */
    private final androidx.activity.result.ActivityResultLauncher<Intent> unlockHidden = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK) return;
                showHidden();
                offerOwnHiddenLock();
            });

    /**
     * The pull held: hidden notes' lock first. Its first lock is the main lock as it is now (or the
     * account's, set on another device); with no lock anywhere, one is chosen here.
     */
    private void askForHidden() {
        pullRunnable = null;
        pullStartY = -1;
        if (showingHidden) return;
        getWindow().getDecorView().performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        executor.execute(() -> {
            boolean ready = HiddenLock.prepare(this);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (ready) {
                    unlockHidden.launch(new Intent(this, UnlockActivity.class)
                            .putExtra(UnlockActivity.EXTRA_REALM, UnlockActivity.REALM_NOTES));
                } else {
                    chooseHiddenLock("Choose a lock for hidden notes", this::showHidden);
                }
            });
        });
    }

    /** Once, while the lock is still the one it started with: suggest one of its own. */
    private void offerOwnHiddenLock() {
        if (!SecurityHelper.getAppPrefs(this).getBoolean(HiddenLock.INHERITED, false)) return;
        SecurityHelper.getAppPrefs(this).edit().remove(HiddenLock.INHERITED).apply();
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Give hidden notes their own lock?")
                .setMessage("They still open with the lock they started with. A lock used only here keeps them private even from someone who knows your other codes.")
                .setPositiveButton("Choose a lock", (d, w) -> chooseHiddenLock("A lock for hidden notes", null))
                .setNegativeButton("Keep it", null)
                .show();
    }

    /** A new lock for hidden notes: its kind, then entered twice. {@code after} runs once it's saved. */
    private void chooseHiddenLock(String title, Runnable after) {
        String[] kinds = {"PIN", "Password", "Pattern"}, types = {"PIN", "PASSWORD", "PATTERN"};
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setItems(kinds, (d, which) -> UnlockActivity.askForNewLock(this, types[which], "New " + kinds[which].toLowerCase(java.util.Locale.ROOT),
                        first -> UnlockActivity.askForNewLock(this, types[which], "Once more", second -> {
                            if (!first.equals(second)) {
                                Toast.makeText(this, "They didn't match. Try again.", Toast.LENGTH_LONG).show();
                                return;
                            }
                            executor.execute(() -> {
                                boolean saved;
                                try {
                                    HiddenLock.set(this, types[which], first);
                                    saved = true;
                                } catch (Exception e) {
                                    saved = false;
                                }
                                boolean ok = saved;
                                runOnUiThread(() -> {
                                    Toast.makeText(this, ok ? "Lock saved" : "Couldn't save the lock", Toast.LENGTH_SHORT).show();
                                    if (ok && after != null) after.run();
                                });
                            });
                        })))
                .show();
    }

    /** The hidden notes, until Back, the up arrow, or leaving the app. */
    private void showHidden() {
        pullRunnable = null;
        pullStartY = -1;
        if (showingHidden) return;
        showingHidden = true;
        backFromHidden.setEnabled(true);
        invalidateOptionsMenu();
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle("Hidden notes");
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        ((View) findViewById(R.id.filterChips).getParent()).setVisibility(View.GONE);
        applyFilter();
    }

    private void leaveHidden() {
        if (!showingHidden) return;
        leaveBin(); // The hidden notes' bin goes with them.
        showingHidden = false;
        backFromHidden.setEnabled(false);
        invalidateOptionsMenu();
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle("Notes");
            getSupportActionBar().setDisplayHomeAsUpEnabled(false);
        }
        ((View) findViewById(R.id.filterChips).getParent()).setVisibility(View.VISIBLE);
        applyFilter();
    }

    /** Leaving the app (Home, Recents) hides them again; opening one of them doesn't. */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        leaveHidden();
    }

    private void startSecretTimer() {
        secretRunnable = this::triggerSecretAction;
        secretHandler.postDelayed(secretRunnable, 2000);
    }

    private void cancelSecretTimer() {
        if (secretRunnable != null) {
            secretHandler.removeCallbacks(secretRunnable);
            secretRunnable = null;
        }
        isSecretTriggering = false;
    }

    private void triggerSecretAction() {
        Vibrator vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(100);
            }
        }
        if (!secretToRight) {
            startActivity(new Intent(this, UnlockActivity.class));
            return;
        }
        // The first visit creates the chat space's main vault before its lock screen shows.
        executor.execute(() -> {
            ChatVaults.ensureMain(getApplicationContext());
            runOnUiThread(() -> startActivity(new Intent(this, UnlockActivity.class)
                    .putExtra(UnlockActivity.EXTRA_REALM, UnlockActivity.REALM_CHAT)));
        });
    }
}
