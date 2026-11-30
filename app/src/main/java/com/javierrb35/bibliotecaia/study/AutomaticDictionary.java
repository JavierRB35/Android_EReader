package com.javierrb35.bibliotecaia.study;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Non-modal overlay tied to the current selection, not to the book or annotation. */
public final class AutomaticDictionary {
    private static final ExecutorService IO=Executors.newFixedThreadPool(2);
    private final Activity activity;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final FrameLayout root;
    private final Lookup lookup;
    private final TextView title, result, source;
    private final LinearLayout panel;
    private String selected;
    private Runnable pending;
    private Future<?> running;
    private long generation;
    interface Lookup { DictionaryLookup.Entry find(String word) throws Exception; }

    public AutomaticDictionary(Activity activity) { this(activity,DictionaryLookup::lookup); }
    AutomaticDictionary(Activity activity,Lookup lookup) {
        this.activity=activity;
        this.lookup=lookup;
        View content=activity.findViewById(android.R.id.content);
        root=content instanceof FrameLayout ? (FrameLayout)content : null;
        panel=new LinearLayout(activity);
        panel.setTag("automatic-dictionary-panel");
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18),dp(12),dp(18),dp(12));
        boolean dark=(activity.getResources().getConfiguration().uiMode & 48)==32;
        int fg=dark?Color.WHITE:Color.rgb(32,32,32);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(dark?Color.rgb(35,35,35):Color.rgb(250,250,250));
        bg.setCornerRadii(new float[]{dp(18),dp(18),dp(18),dp(18),0,0,0,0});
        panel.setBackground(bg);
        panel.setElevation(dp(12));
        panel.setFocusable(false);
        panel.setClickable(false);
        title=new TextView(activity);
        title.setTextSize(19); title.setTextColor(fg);
        title.setTypeface(null,android.graphics.Typeface.BOLD);
        panel.addView(title);
        result=new TextView(activity);
        result.setTextSize(15); result.setTextColor(fg);
        ScrollView scroll=new ScrollView(activity);
        scroll.setFocusable(false);
        scroll.addView(result);
        panel.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
        // Bound the height without moving the underlying reader or its selection.
        result.setMaxHeight(dp(130));
        result.setVerticalScrollBarEnabled(true);
        result.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        source=new TextView(activity);
        source.setTextSize(12); source.setTextColor(fg);
        panel.addView(source);
        source.setVisibility(View.GONE);
        source.setFocusable(false);
        result.setFocusable(false);
    }
    public void update(String selection) {
        String word=DictionaryLookup.word(selection);
        if(word==null) { if(selected!=null) clear(); return; }
        if(root==null || activity.isFinishing() || activity.isDestroyed()) return;
        if(word.equals(selected)) return;
        clear();
        selected=word;
        final long token=generation;
        title.setText(word);
        result.setText("Buscando definición…");
        source.setVisibility(View.GONE);
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        root.addView(panel,params);
        pending=()->{
            if(token!=generation) return;
            running=IO.submit(()->{
                DictionaryLookup.Entry entry=null;
                boolean failed=false;
                try { entry=lookup.find(word); } catch(Exception e) { failed=true; }
                final DictionaryLookup.Entry found=entry;
                final boolean unavailable=failed;
                main.post(()->{
                    if(token!=generation || panel.getParent()!=root || activity.isFinishing() || activity.isDestroyed()) return;
                    if(found==null) {
                        result.setText(unavailable?"Diccionario no disponible. Comprueba la conexión.":"No se encontró una definición.");
                        return;
                    }
                    result.setText(found.definition);
                    source.setText(DictionaryLookup.LICENSE+" · Ver entrada");
                    source.setVisibility(View.VISIBLE);
                    source.setOnClickListener(v->{
                        try { activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(found.url))); }
                        catch(android.content.ActivityNotFoundException ignored) { }
                    });
                });
            });
        };
        main.postDelayed(pending,250);
    }
    public void clear() {
        generation++;
        selected=null;
        if(pending!=null) { main.removeCallbacks(pending); pending=null; }
        if(running!=null) { running.cancel(true); running=null; }
        if(root!=null && panel.getParent()==root) root.removeView(panel);
        source.setOnClickListener(null);
    }
    private int dp(int n) { return Math.round(activity.getResources().getDisplayMetrics().density*n); }

    /** Observe handle movements as well as ActionMode callbacks, without polling. */
    static final class NativeSelection implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        final Activity activity;
        final TextView text;
        AutomaticDictionary dictionary;
        boolean active;
        NativeSelection(Activity activity,TextView text) { this.activity=activity; this.text=text; }
        void start() {
            if(active || !text.isAttachedToWindow()) return;
            active=true;
            dictionary=new AutomaticDictionary(activity);
            text.getViewTreeObserver().addOnPreDrawListener(this);
            text.addOnAttachStateChangeListener(this);
            refresh();
        }
        void refresh() {
            if(!active) return;
            int a=text.getSelectionStart(), b=text.getSelectionEnd();
            CharSequence value=text.getText();
            int start=Math.min(a,b),end=Math.max(a,b);
            dictionary.update(start>=0 && end>start && end<=value.length()?value.subSequence(start,end).toString():null);
        }
        void stop() {
            if(!active) return;
            active=false;
            if(text.getViewTreeObserver().isAlive()) text.getViewTreeObserver().removeOnPreDrawListener(this);
            text.removeOnAttachStateChangeListener(this);
            dictionary.clear();
            dictionary=null;
        }
        @Override public boolean onPreDraw() { refresh(); return true; }
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) { stop(); }
    }
}
