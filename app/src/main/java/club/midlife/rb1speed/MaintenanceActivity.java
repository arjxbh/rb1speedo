package club.midlife.rb1speed;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;

public final class MaintenanceActivity extends Activity {
    private Maintenance state;
    private LinearLayout list;
    private int pad;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        state = new Maintenance(this);
        pad = Math.round(16 * getResources().getDisplayMetrics().density);
        ScrollView scroll = new ScrollView(this);
        list = column();
        scroll.addView(list);
        scroll.setFitsSystemWindows(true);
        setContentView(scroll);
        render();
    }
    private LinearLayout column() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        return box;
    }
    private TextView text(LinearLayout box, String value, int size) {
        TextView label = new TextView(this);
        label.setText(value); label.setTextSize(size); box.addView(label);
        return label;
    }
    private void button(String title, View.OnClickListener click) {
        Button b = new Button(this); b.setText(title); b.setAllCaps(false);
        b.setOnClickListener(click); list.addView(b);
    }
    private void render() {
        list.removeAllViews();
        text(list, "Maintenance minder", 24);
        button("Distance units · " + (state.km() ? "Kilometers" : "Miles"), new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MaintenanceActivity.this).setTitle("Distance units")
                    .setSingleChoiceItems(new String[]{"Miles (mi)", "Kilometers (km)"}, state.km() ? 1 : 0, new DialogInterface.OnClickListener() { public void onClick(DialogInterface dialog, int index) {
                        state.prefs.edit().putBoolean("km", index == 1).apply(); dialog.dismiss(); render();
                    }}).show();
            }
        });
        button(state.configured() ? "Estimated odometer · " + state.format(state.odometer()) : "Set current odometer",
            new View.OnClickListener() { public void onClick(View v) { editDistance(null); }});
        if (!state.configured()) {
            text(list, "Enter the car’s odometer to start tracking. Set service intervals using your vehicle’s maintenance schedule.", 16);
            return;
        }
        for (MaintenanceItem item : MaintenanceItem.values()) {
            boolean due = state.due(item, LocalDate.now());
            button(item.title + (due ? " · DUE" : "") + "\n" + state.details(item), new View.OnClickListener() { public void onClick(View v) { editItem(item); }});
        }
        text(list, "The odometer advances with live GPS distance while the dashboard tracks your drive. Correct it here after untracked trips.", 14);
        button("Done", new View.OnClickListener() { public void onClick(View v) { finish(); }});
    }

    private void editItem(MaintenanceItem item) {
        if (item.distanceBased()) { editDistance(item); return; }
        if (item == MaintenanceItem.PRESSURE) {
            boolean enabled = state.prefs.getBoolean("weather", false);
            AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(item.title)
                .setMessage(state.details(item) + "\n\nWeather data by Open-Meteo (open-meteo.com). When enabled, RB1 sends a GPS location rounded to 0.1° to compare daily averages over the last week. A swing of 10°C (18°F) lights the reminder.")
                .setNegativeButton("Close", null)
                .setNeutralButton(enabled ? "Turn off weather" : "Enable weather", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    state.prefs.edit().putBoolean("weather", !enabled).apply(); render();
                }});
            if (enabled) dialog.setPositiveButton("Pressure checked", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                state.prefs.edit().putLong("pressureChecked", LocalDate.now(ZoneOffset.UTC).toEpochDay())
                    .putBoolean("pressureDue", false).apply(); render();
            }});
            dialog.show(); return;
        }
        new AlertDialog.Builder(this).setTitle(item.title)
            .setMessage("Last service: " + state.serviceDay(item) + "\n" + state.details(item))
            .setPositiveButton("Serviced today", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { state.serviceDay(item, LocalDate.now()); render(); }})
            .setNeutralButton("Set service date", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                LocalDate day = state.serviceDay(item);
                DatePickerDialog picker = new DatePickerDialog(MaintenanceActivity.this, new DatePickerDialog.OnDateSetListener() { public void onDateSet(DatePicker view, int year, int month, int date) {
                    state.serviceDay(item, LocalDate.of(year, month + 1, date)); render();
                }}, day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth());
                picker.getDatePicker().setMaxDate(System.currentTimeMillis()); picker.show();
            }}).setNegativeButton("Cancel", null).show();
    }

    private EditText field(LinearLayout box, String title, double miles) {
        TextView label = text(box, title + " (" + state.unit() + ")", 15);
        EditText field = new EditText(this); field.setId(View.generateViewId()); label.setLabelFor(field.getId());
        field.setSingleLine(true); field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        if (miles >= 0) field.setText(new DecimalFormat("0.###", DecimalFormatSymbols.getInstance(Locale.US)).format(state.display(miles)));
        field.setSelectAllOnFocus(true); box.addView(field); return field;
    }
    private double read(EditText field, boolean positive) {
        try {
            double value = Double.parseDouble(field.getText().toString());
            if (Double.isFinite(value) && value >= 0 && value <= 1e9 && (!positive || value > 0)) return state.miles(value);
        } catch (NumberFormatException ignored) {}
        field.setError(positive ? "Enter a positive interval." : "Enter a valid odometer reading.");
        return -1;
    }
    private void editDistance(MaintenanceItem item) {
        LinearLayout box = column();
        boolean odo = item == null;
        double interval = odo ? 0 : state.interval(item);
        EditText value = field(box, odo ? "Current odometer" : "Service interval",
            odo ? (state.configured() ? state.odometer() : -1) : interval > 0 ? interval : -1);
        EditText last = odo ? null : field(box, "Odometer at last service", interval > 0 ? state.serviced(item) : state.odometer());
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(odo ? "Set odometer" : item.title)
            .setView(box).setPositiveButton("Save", null).setNegativeButton("Cancel", null);
        if (!odo && interval > 0) builder.setNeutralButton("Serviced now", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            state.service(item, interval, state.odometer()); render();
        }});
        AlertDialog dialog = builder.create(); dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            double entered = read(value, !odo);
            if (entered < 0) return;
            if (odo) state.odometer(entered);
            else {
                double baseline = read(last, false);
                if (baseline < 0) return;
                // A prefilled reading can round up by half a displayed increment.
                if (baseline > state.odometer() + state.miles(0.0005)) {
                    last.setError("Last service cannot exceed the current odometer."); return;
                }
                state.service(item, entered, Math.min(baseline, state.odometer()));
            }
            dialog.dismiss(); render();
        }});
    }
}
