package com.javierrb35.bibliotecaia.study;

import android.app.Activity;
import android.content.Intent;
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
    /** The reading theme, not the phone's; read on every lookup because it can change meanwhile. */
    private void paint() {
        int[] colors=com.javierrb35.bibliotecaia.reader.ReaderDialogs.panelColors(activity);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(colors[0]);
        bg.setCornerRadii(new float[]{dp(18),dp(18),dp(18),dp(18),0,0,0,0});
        panel.setBackground(bg);
        title.setTextColor(colors[1]);
        result.setTextColor(colors[1]);
        source.setTextColor(colors[3]);
    }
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
        panel.setElevation(dp(12));
        panel.setFocusable(false);
        panel.setClickable(false);
        title=new TextView(activity);
        title.setTextSize(19);
        title.setTypeface(null,android.graphics.Typeface.BOLD);
        panel.addView(title);
        result=new TextView(activity);
        result.setTextSize(15);
        ScrollView scroll=new ScrollView(activity);
        scroll.setFocusable(false);
        scroll.addView(result);
        panel.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
        // Bound the height without moving the underlying reader or its selection.
        result.setMaxHeight(dp(130));
        result.setVerticalScrollBarEnabled(true);
        result.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        source=new TextView(activity);
        source.setTextSize(12);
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
        paint();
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
                    source.setText((found.origin==null?"":"Viene de: "+found.origin+"\n")
                        +DictionaryLookup.LICENSE+" · Ver entrada");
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

    /**
     * Hardware Back can be consumed by the floating text toolbar or another
     * focused child before the TextView key listener. Dispatch at the owning
     * Activity window first, but only for a currently visible native dictionary.
     * Keep a single wrapper per window and detach registrations with their views.
     */
    private static final class NativeBackWindow extends androidx.appcompat.view.WindowCallbackWrapper {
        final android.view.Window window;
        final android.view.Window.Callback previous;
        final java.util.ArrayList<NativeSelection> observers=new java.util.ArrayList<>();
        NativeSelection tracking;
        NativeBackWindow(android.view.Window window,android.view.Window.Callback previous) {
            super(previous);
            this.window=window; this.previous=previous;
        }
        static NativeBackWindow attach(NativeSelection observer) {
            android.view.Window window=observer.activity.getWindow();
            android.view.Window.Callback callback=window.getCallback();
            NativeBackWindow dispatcher;
            if(callback instanceof NativeBackWindow) dispatcher=(NativeBackWindow)callback;
            else {
                dispatcher=new NativeBackWindow(window,callback);
                window.setCallback(dispatcher);
            }
            dispatcher.observers.add(observer);
            return dispatcher;
        }
        void detach(NativeSelection observer) {
            observers.remove(observer);
            if(tracking==observer) tracking=null;
            if(observers.isEmpty() && window.getCallback()==this) window.setCallback(previous);
        }
        /** New user input means a later toolbar belongs to a new selection. */
        private void userInput() {
            for(int i=0;i<observers.size();i++) observers.get(i).refuseLateMode=false;
        }
        @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
            if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN) userInput();
            return super.dispatchTouchEvent(event);
        }
        @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
            if(event.getKeyCode()!=android.view.KeyEvent.KEYCODE_BACK &&
                event.getAction()==android.view.KeyEvent.ACTION_DOWN) userInput();
            if(event.getKeyCode()==android.view.KeyEvent.KEYCODE_BACK) {
                if(event.getAction()==android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount()==0) {
                    tracking=null;
                    for(int i=observers.size()-1;i>=0;i--) {
                        NativeSelection candidate=observers.get(i);
                        if(candidate.observing && candidate.dictionary!=null &&
                            candidate.text.isShown() && candidate.text.hasWindowFocus()) {
                            tracking=candidate;
                            break;
                        }
                    }
                    if(tracking!=null) return true;
                } else if(event.getAction()==android.view.KeyEvent.ACTION_DOWN && tracking!=null) {
                    return true;
                } else if(event.getAction()==android.view.KeyEvent.ACTION_UP && tracking!=null) {
                    NativeSelection selected=tracking;
                    tracking=null;
                    if(!event.isCanceled()) selected.dismissSelection();
                    return true;
                }
            }
            return super.dispatchKeyEvent(event);
        }
    }

    /** Observe actual native selection, not only the delayed Android text-classifier toolbar. */
    static final class NativeSelection implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener, View.OnKeyListener {
        final Activity activity;
        final TextView text;
        AutomaticDictionary dictionary;
        boolean observing, modeActive, suppressed, backKeyTracking;
        /**
         * Android finishes a selection asynchronously, once the TextClassifier
         * answers or times out (200-500 ms), and then re-applies the selected
         * range and starts its toolbar. After Back dismisses a word, until the
         * user touches or types again, any selection that reappears is that
         * stale platform request: collapse it and refuse its toolbar, otherwise
         * the dismissed word and its dictionary come back on their own.
         */
        boolean refuseLateMode;
        android.view.ActionMode actionMode;
        androidx.activity.OnBackPressedCallback back;
        NativeBackWindow windowBack;
        int suppressedStart=-1, suppressedEnd=-1;
        NativeSelection(Activity activity,TextView text) { this.activity=activity; this.text=text; }
        void observe() {
            text.addOnAttachStateChangeListener(this);
            if(text.isAttachedToWindow()) onViewAttachedToWindow(text);
        }
        /** @return false when the toolbar belongs to a selection already dismissed. */
        boolean start(android.view.ActionMode mode) {
            if(refuseLateMode) {
                // Returning false from onCreateActionMode makes the platform
                // drop this toolbar and collapse the selection it re-applied.
                suppressed=true;
                suppressedStart=Math.min(text.getSelectionStart(),text.getSelectionEnd());
                suppressedEnd=Math.max(text.getSelectionStart(),text.getSelectionEnd());
                return false;
            }
            actionMode=mode;
            modeActive=true;
            // A delayed platform toolbar must not resurrect a dismissed range.
            refresh();
            return true;
        }
        void refresh() {
            if(!observing) return;
            int a=text.getSelectionStart(), b=text.getSelectionEnd();
            CharSequence value=text.getText();
            int start=Math.min(a,b),end=Math.max(a,b);
            boolean valid=start>=0 && end>start && end<=value.length();
            if(valid && refuseLateMode) {
                if(value instanceof android.text.Spannable)
                    android.text.Selection.setSelection((android.text.Spannable)value,end);
                valid=false;
            }
            if(!valid) suppressed=false;
            if(suppressed && (start!=suppressedStart || end!=suppressedEnd)) suppressed=false;
            String word=valid && !suppressed && (text.hasFocus() || modeActive)
                && text.isShown() && text.hasWindowFocus()
                ? DictionaryLookup.word(value.subSequence(start,end).toString()) : null;
            if(word==null) {
                if(dictionary!=null) { dictionary.clear(); dictionary=null; }
                if(back!=null) back.setEnabled(false);
                return;
            }
            if(dictionary==null) dictionary=new AutomaticDictionary(activity);
            dictionary.update(word);
            if(back!=null) back.setEnabled(true);
        }
        void stop() {
            modeActive=false;
            actionMode=null;
            if(back!=null) back.setEnabled(false);
            suppressed=true;
            suppressedStart=Math.min(text.getSelectionStart(),text.getSelectionEnd());
            suppressedEnd=Math.max(text.getSelectionStart(),text.getSelectionEnd());
            if(dictionary!=null) { dictionary.clear(); dictionary=null; }
        }

        private void dismissSelection() {
            android.view.ActionMode mode=actionMode;
            stop();
            refuseLateMode=true;
            CharSequence value=text.getText();
            if(value instanceof android.text.Spannable) {
                int end=text.getSelectionEnd();
                if(end>=0 && end<=value.length())
                    android.text.Selection.setSelection((android.text.Spannable)value,end);
                else android.text.Selection.removeSelection((android.text.Spannable)value);
            }
            if(mode!=null) mode.finish();
            text.invalidate();
        }
        @Override public boolean onKey(View view,int keyCode,android.view.KeyEvent event) {
            if(keyCode!=android.view.KeyEvent.KEYCODE_BACK) return false;
            // Hardware/key Back reaches the focused TextView before Activity.
            // The dispatcher remains responsible for the system back gesture.
            if(event.getAction()==android.view.KeyEvent.ACTION_DOWN) {
                if(event.getRepeatCount()==0) backKeyTracking=dictionary!=null;
                return backKeyTracking;
            }
            if(event.getAction()==android.view.KeyEvent.ACTION_UP && backKeyTracking) {
                backKeyTracking=false;
                if(!event.isCanceled()) dismissSelection();
                return true;
            }
            return false;
        }
        @Override public boolean onPreDraw() { refresh(); return true; }
        @Override public void onViewAttachedToWindow(View v) {
            if(observing) return;
            observing=true;
            text.setOnKeyListener(this);
            windowBack=NativeBackWindow.attach(this);
            if(activity instanceof androidx.activity.ComponentActivity) {
                back=new androidx.activity.OnBackPressedCallback(false) {
                    @Override public void handleOnBackPressed() {
                        dismissSelection();
                    }
                };
                ((androidx.activity.ComponentActivity)activity).getOnBackPressedDispatcher().addCallback(back);
            }
            text.getViewTreeObserver().addOnPreDrawListener(this);
        }
        @Override public void onViewDetachedFromWindow(View v) {
            stop();
            observing=false;
            backKeyTracking=false;
            refuseLateMode=false;
            text.setOnKeyListener(null);
            if(windowBack!=null) { windowBack.detach(this); windowBack=null; }
            if(back!=null) { back.remove(); back=null; }
            if(text.getViewTreeObserver().isAlive()) text.getViewTreeObserver().removeOnPreDrawListener(this);
        }
    }
}
