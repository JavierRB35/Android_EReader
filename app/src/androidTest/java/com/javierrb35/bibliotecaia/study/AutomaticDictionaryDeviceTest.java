package com.javierrb35.bibliotecaia.study;

import android.app.Activity;
import android.widget.FrameLayout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.core.app.ActivityScenario;
import com.javierrb35.bibliotecaia.ui.MainActivity;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class AutomaticDictionaryDeviceTest {
    @Test public void dismissesOnMultiwordAndIgnoresLateAnswer() throws Exception {
        CountDownLatch started=new CountDownLatch(1);
        CountDownLatch release=new CountDownLatch(1);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            final AutomaticDictionary[] dictionary=new AutomaticDictionary[1];
            final FrameLayout[] root=new FrameLayout[1];
            final int[] initial=new int[1];
            scenario.onActivity(activity->{
                root[0]=activity.findViewById(android.R.id.content);
                initial[0]=root[0].getChildCount();
                dictionary[0]=new AutomaticDictionary(activity,word->{
                    started.countDown();
                    try { release.await(4,TimeUnit.SECONDS); } catch(InterruptedException ignored) {}
                    return new DictionaryLookup.Entry("Definición tardía", "https://es.wiktionary.org/wiki/rijoso");
                });
                dictionary[0].update("rijoso");
                assertEquals(initial[0]+1,root[0].getChildCount());
                assertTrue(contains(root[0].getChildAt(initial[0]),"Buscando definición"));
            });
            assertTrue(started.await(5,TimeUnit.SECONDS));
            scenario.onActivity(activity->{
                dictionary[0].update("dos palabras");
                assertEquals(initial[0],root[0].getChildCount());
                dictionary[0].clear();
            });
            release.countDown();
            scenario.onActivity(activity->assertEquals(initial[0],root[0].getChildCount()));
        } finally { release.countDown(); }
    }

    @Test public void nativeBackConsumesOnlyBackAndLateToolbarCannotRestoreDismissedRange() {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->{
                TextView text=new TextView(activity);
                text.setText("rijoso",TextView.BufferType.SPANNABLE);
                text.setTextIsSelectable(true);
                FrameLayout root=activity.findViewById(android.R.id.content);
                root.addView(text,new FrameLayout.LayoutParams(-1,200));
                AutomaticDictionary.NativeSelection selection=new AutomaticDictionary.NativeSelection(activity,text);
                selection.observe();
                android.text.Selection.setSelection((android.text.Spannable)text.getText(),0,6);
                selection.dictionary=new AutomaticDictionary(activity,word->null);
                selection.dictionary.update("rijoso");
                assertFalse(selection.onKey(text,android.view.KeyEvent.KEYCODE_A,
                    new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.KEYCODE_A)));
                assertTrue(selection.onKey(text,android.view.KeyEvent.KEYCODE_BACK,
                    new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.KEYCODE_BACK)));
                assertTrue(selection.onKey(text,android.view.KeyEvent.KEYCODE_BACK,
                    new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,android.view.KeyEvent.KEYCODE_BACK)));
                assertNull(root.findViewWithTag("automatic-dictionary-panel"));
                assertEquals(text.getSelectionStart(),text.getSelectionEnd());
                // Simulate a delayed classifier callback with its obsolete range.
                android.text.Selection.setSelection((android.text.Spannable)text.getText(),0,6);
                selection.start(null);
                assertNull(root.findViewWithTag("automatic-dictionary-panel"));
                assertFalse(activity.isFinishing());
                root.removeView(text);
            });
        }
    }
    private static boolean contains(View view,String text) {
        if(view instanceof TextView && ((TextView)view).getText().toString().contains(text)) return true;
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) if(contains(group.getChildAt(i),text)) return true;
        }
        return false;
    }
}
