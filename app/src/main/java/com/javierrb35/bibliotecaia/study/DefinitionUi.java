package com.javierrb35.bibliotecaia.study;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Button;
import android.widget.Toast;
import android.widget.ScrollView;
import android.widget.TextView;

/** Menú de selección nativo + explicación navegable. Utilizado también en pruebas Android. */
public final class DefinitionUi {
    private static final int DEFINE_ACTION_ID=0x5C120;
    /** Before Android's own Copy (order 5) and the system category: first in the selection bar. */
    private static final int ORDER_UNDERLINE=1,ORDER_ANNOTATE=2,ORDER_DEFINE=3;
    /** Reuse exactly the Scriptura study actions with EPUB's Readium selection callback. */
    public static void populateSelectionMenu(Menu menu) {
        if(menu==null)return;
        // Readium 3.0 custom ActionMode replaces the WebView's default menu.
        // Supply the Android IDs explicitly; EPUB handlers implement their behavior.
        preserveNativeTextActions(menu);
        // Revisión UX 1.0: marking is what a reader selects text for, so it comes
        // first in the bar instead of hiding behind «⋮».
        addIfAbsent(menu,UNDERLINE_ACTION_ID,"Subrayar",MenuItem.SHOW_AS_ACTION_IF_ROOM,ORDER_UNDERLINE);
        addIfAbsent(menu,ANNOTATE_ACTION_ID,"Anotar",MenuItem.SHOW_AS_ACTION_IF_ROOM,ORDER_ANNOTATE);
        addIfAbsent(menu,DEFINE_ACTION_ID,"Definir",MenuItem.SHOW_AS_ACTION_IF_ROOM,ORDER_DEFINE);
        addIfAbsent(menu,GEMINI_FRAGMENT_ACTION_ID,"Interpretar con IA",MenuItem.SHOW_AS_ACTION_NEVER,Menu.CATEGORY_SECONDARY);
    }
    /** Maintain native IDs: TextView delegates to Android; Readium implements the actions. */
    public static void preserveNativeTextActions(Menu menu){
        if(menu==null)return;
        nativeAction(menu,android.R.id.copy,"Copiar",MenuItem.SHOW_AS_ACTION_ALWAYS);
        nativeAction(menu,android.R.id.selectAll,"Seleccionar todo",MenuItem.SHOW_AS_ACTION_IF_ROOM);
        nativeAction(menu,android.R.id.shareText,"Compartir",MenuItem.SHOW_AS_ACTION_NEVER);
        // Read-only book content cannot be pasted into. Editable fields retain
        // Android's native Paste/Cut menu; we do not add unusable actions here.
    }
    private static void nativeAction(Menu menu,int id,String title,int show){
        MenuItem item=menu.findItem(id);
        if(item==null)item=menu.add(Menu.NONE,id,Menu.CATEGORY_SYSTEM,title);
        item.setShowAsAction(show);
    }
    private static void addIfAbsent(Menu menu,int id,String title,int show,int order) {
        if(menu.findItem(id)==null)menu.add(Menu.NONE,id,order,title).setShowAsAction(show);
    }
    public static boolean isDefinition(int itemId){return itemId==DEFINE_ACTION_ID;}
    public static boolean isAnnotate(int itemId){return itemId==ANNOTATE_ACTION_ID;}
    public static boolean isUnderline(int itemId){return itemId==UNDERLINE_ACTION_ID;}
    public static boolean isExplain(int itemId){return itemId==GEMINI_FRAGMENT_ACTION_ID;}
    public static boolean isStudyAction(int itemId){
        return isDefinition(itemId)||isAnnotate(itemId)||isUnderline(itemId)||isExplain(itemId);
    }
    private DefinitionUi(){}

    public interface Delegate {
        void openExternal(String url);
        void explainWithGemini(String word);
        void showError(String message);
        // Resolve the ORIGINAL range synchronously, before ActionMode closes.
        default DefinitionAnnotation.Target captureAnnotation(String quote,int start,int end){return null;}
    }
    public interface SelectionHandler {
        void onAnnotate(String quote,int start,int end);
    }
    public interface UnderlineHandler {
        void onUnderline(String quote,int start,int end);
    }
    private static final int ANNOTATE_ACTION_ID=0x5C121;
    private static final int UNDERLINE_ACTION_ID=0x5C122;
    private static final int GEMINI_FRAGMENT_ACTION_ID=0x5C123;
    private static final int VIEW_SAVED_MARK_ACTION_ID=0x5C124;
    public interface FragmentHandler {
        void onExplainSelection(String selected,int start,int end);
    }
    /** Same exact painted spans used by tapping; never resolve notes by quote alone. */
    public interface SavedMarkHandler {
        boolean hasSavedMark(int start,int end);
        void onShowSavedMark(int start,int end);
    }
    /** Permite al lector mantener una selección al tocar una acción fija externa. */
    public interface SelectionLifecycle {
        void onSelectionChanged(int start,int end);
        void onSelectionFinished();
    }
    public static void attach(Activity activity,TextView textView,boolean geminiEnabled,Delegate delegate){
        attach(activity,textView,geminiEnabled,delegate,null,null,null);
    }
    public static void attach(Activity activity,TextView textView,boolean geminiEnabled,
                              Delegate delegate,SelectionHandler selectionHandler){
        attach(activity,textView,geminiEnabled,delegate,selectionHandler,null,null);
    }
    public static void attach(Activity activity,TextView textView,boolean geminiEnabled,
                              Delegate delegate,SelectionHandler selectionHandler,
                              UnderlineHandler underlineHandler){
        attach(activity,textView,geminiEnabled,delegate,selectionHandler,underlineHandler,null);
    }
    public static void attach(Activity activity,TextView textView,boolean geminiEnabled,
                              Delegate delegate,SelectionHandler selectionHandler,
                              UnderlineHandler underlineHandler,FragmentHandler fragmentHandler){
        attach(activity,textView,geminiEnabled,delegate,selectionHandler,
            underlineHandler,fragmentHandler,null);
    }
    public static void attach(Activity activity,TextView textView,boolean geminiEnabled,
                              Delegate delegate,SelectionHandler selectionHandler,
                              UnderlineHandler underlineHandler,FragmentHandler fragmentHandler,
                              SelectionLifecycle lifecycle){
        attach(activity,textView,geminiEnabled,delegate,selectionHandler,
            underlineHandler,fragmentHandler,lifecycle,null);
    }
    public static void attach(Activity activity,TextView textView,boolean geminiEnabled,
                              Delegate delegate,SelectionHandler selectionHandler,
                              UnderlineHandler underlineHandler,FragmentHandler fragmentHandler,
                              SelectionLifecycle lifecycle,SavedMarkHandler savedMarkHandler){
        // No reemplazar ni consumir las acciones nativas Copiar/Compartir/Seleccionar todo.
        textView.setTextIsSelectable(true);
        // Algunos TextView no se marcan como long-clickable por el motor de
        // selección; sin este ajuste la pulsación nunca lanza ActionMode.
        textView.setLongClickable(true);
        final AutomaticDictionary.NativeSelection automatic=new AutomaticDictionary.NativeSelection(activity,textView);
        automatic.observe();
        textView.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
            private void ensureDefine(Menu menu){
                if(menu.findItem(DEFINE_ACTION_ID)==null){
                    MenuItem define=menu.add(Menu.NONE,DEFINE_ACTION_ID,ORDER_DEFINE,"Definir");
                    // Copy is the primary Android action; custom study actions use free room.
                    define.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                }
            }
            private void ensureAnnotate(Menu menu){
                if(selectionHandler!=null&&menu.findItem(ANNOTATE_ACTION_ID)==null){
                    MenuItem annotate=menu.add(Menu.NONE,ANNOTATE_ACTION_ID,ORDER_ANNOTATE,"Anotar");
                    annotate.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                }
            }
            private void ensureUnderline(Menu menu){
                if(underlineHandler!=null&&menu.findItem(UNDERLINE_ACTION_ID)==null){
                    MenuItem underline=menu.add(Menu.NONE,UNDERLINE_ACTION_ID,
                        ORDER_UNDERLINE,"Subrayar");
                    underline.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                }
            }
            private void ensureExplainFragment(Menu menu){
                if(fragmentHandler!=null&&menu.findItem(GEMINI_FRAGMENT_ACTION_ID)==null){
                    MenuItem explain=menu.add(Menu.NONE,GEMINI_FRAGMENT_ACTION_ID,
                        Menu.CATEGORY_SECONDARY,"Interpretar con IA");
                    explain.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
                }
            }
            private void ensureViewSavedMark(Menu menu,boolean preparing){
                if(savedMarkHandler==null)return;
                // One UI may create the toolbar before TextView has set the
                // selection. Show the action initially; only hide it once a
                // complete unmarked range is confirmed in onPrepareActionMode.
                MenuItem action=menu.findItem(VIEW_SAVED_MARK_ACTION_ID);
                if(action==null){
                    action=menu.add(Menu.NONE,VIEW_SAVED_MARK_ACTION_ID,
                        Menu.CATEGORY_SECONDARY,"Ver anotación");
                    action.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                }
                if(!preparing){
                    action.setVisible(true);
                }else{
                    int start=textView.getSelectionStart(),end=textView.getSelectionEnd();
                    action.setVisible(start<0||end<=start||
                        savedMarkHandler.hasSavedMark(start,end));
                }
            }
            @Override public boolean onCreateActionMode(ActionMode mode,Menu menu){
                // A late platform toolbar for a selection Back already dismissed.
                if(!automatic.start(mode))return false;
                preserveNativeTextActions(menu);
                ensureDefine(menu);
                ensureAnnotate(menu);
                ensureUnderline(menu);
                ensureExplainFragment(menu);
                ensureViewSavedMark(menu,false);
                reportSelection();
                return true;
            }
            private void reportSelection(){
                automatic.refresh();
                if(lifecycle!=null)
                    lifecycle.onSelectionChanged(textView.getSelectionStart(),
                        textView.getSelectionEnd());
            }
            @Override public boolean onPrepareActionMode(ActionMode mode,Menu menu){
                preserveNativeTextActions(menu);
                ensureDefine(menu);
                ensureAnnotate(menu);
                ensureUnderline(menu);
                ensureExplainFragment(menu);
                ensureViewSavedMark(menu,true);
                reportSelection();
                return true;
            }
            @Override public boolean onActionItemClicked(ActionMode mode,MenuItem item){
                if(item.getItemId()==VIEW_SAVED_MARK_ACTION_ID&&savedMarkHandler!=null){
                    final int start=textView.getSelectionStart(),end=textView.getSelectionEnd();
                    if(start>=0&&end>start&&savedMarkHandler.hasSavedMark(start,end)){
                        if(mode!=null)mode.finish();
                        // ActionMode must finish before the Material note modal is shown.
                        textView.post(()->savedMarkHandler.onShowSavedMark(start,end));
                    }else delegate.showError("Selecciona el texto marcado para ver su anotación.");
                    return true;
                }
                if(item.getItemId()==GEMINI_FRAGMENT_ACTION_ID&&fragmentHandler!=null){
                    int start=textView.getSelectionStart(),end=textView.getSelectionEnd();
                    if(start<0||end<=start)return true;
                    String selected=textView.getText().subSequence(start,end).toString();
                    mode.finish();
                    fragmentHandler.onExplainSelection(selected,start,end);
                    return true;
                }
                if(item.getItemId()==UNDERLINE_ACTION_ID&&underlineHandler!=null){
                    final int start=textView.getSelectionStart(),end=textView.getSelectionEnd();
                    if(start<0||end<=start)return true;
                    String selected=textView.getText().subSequence(start,end).toString();
                    mode.finish();
                    underlineHandler.onUnderline(selected,start,end);
                    return true;
                }
                if(item.getItemId()==ANNOTATE_ACTION_ID && selectionHandler!=null){
                    final int start=textView.getSelectionStart(),end=textView.getSelectionEnd();
                    if(start<0||end<=start)return true;
                    String selected=textView.getText().subSequence(start,end).toString();
                    mode.finish();
                    selectionHandler.onAnnotate(selected,start,end);
                    return true;
                }
                if(item.getItemId()!=DEFINE_ACTION_ID)return false;
                final String original=textView.getText().toString();
                final int start=textView.getSelectionStart(),end=textView.getSelectionEnd();
                final String selected=WordMeaning.searchSelection(original,start,end);
                if(selected==null){
                    delegate.showError("Selecciona una palabra o expresión breve para consultar su significado.");
                    return true;
                }
                // Capture the exact occurrence BEFORE Android clears the selection.
                final ContextualDefinition.Passage passage=ContextualDefinition.fromSelection(original,start,end);
                final DefinitionAnnotation.Target target=delegate.captureAnnotation(original.substring(start,end),start,end);
                if(mode!=null)mode.finish();
                show(activity,selected,geminiEnabled,delegate,passage,target);
                return true;
            }
            @Override public void onDestroyActionMode(ActionMode mode){
                automatic.stop();
                if(lifecycle!=null)lifecycle.onSelectionFinished();
            }
        });
    }

    public static void show(Activity activity,String word,boolean geminiEnabled,Delegate delegate){
        show(activity,word,geminiEnabled,delegate,ContextualDefinition.fromParts("",word,""));
    }

    public static void show(Activity activity,String word,boolean geminiEnabled,Delegate delegate,
                            ContextualDefinition.Passage passage){
        show(activity,word,geminiEnabled,delegate,passage,null);
    }

    public static void show(Activity activity,String word,boolean geminiEnabled,Delegate delegate,
                            ContextualDefinition.Passage passage,DefinitionAnnotation.Target target){
        showWithRequest(activity,word,geminiEnabled,delegate,passage,target,ContextualDefinition::request);
    }

    // Injectable request only for deterministic Android UI regression tests.
    interface DefinitionRequest {
        Runnable request(Activity activity,String query,ContextualDefinition.Passage passage,
                         ContextualDefinition.Callback callback);
    }

    static void showWithRequest(Activity activity,String word,boolean geminiEnabled,Delegate delegate,
                            ContextualDefinition.Passage passage,DefinitionAnnotation.Target target,
                            DefinitionRequest requester){
        final String query=WordMeaning.searchPhrase(word);
        if(query==null){
            delegate.showError("Selecciona una palabra o expresión breve para consultar su significado.");
            return;
        }
        // The reading theme in a reader, the app's colours elsewhere: it was always white.
        final int[] colors=com.javierrb35.bibliotecaia.reader.ReaderDialogs.panelColors(activity);
        final int SURFACE=colors[0],TEXT=colors[1],GOLD=colors[2],MUTED=colors[3];
        int pad=dp(activity,16);
        int maxHeight=(int)(activity.getResources().getDisplayMetrics().heightPixels*.68f);
        LinearLayout content=new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad,pad,pad,pad);
        addText(activity,content,query,22,TEXT,true,0);
        addText(activity,content,"Definición en este contexto · IA",16,GOLD,true,12);
        final TextView aiResult=addText(activity,content,
            geminiEnabled?"Consultando el significado en el pasaje…":
                "Configura Gemini o Groq en Ajustes para obtener una definición contextual.",
            16,TEXT,false,8);
        aiResult.setTextIsSelectable(true);
        final TextView aiSource=addText(activity,content,
            passage.getHasContext()?
                "Se envía solo la expresión y un fragmento breve de su entorno al proveedor de IA configurado.":
                "No hay texto circundante disponible; la IA solo puede dar una definición general.",
            12,MUTED,false,8);
        final Button addNote=new Button(activity);
        addNote.setText("Añadir como anotación");
        addNote.setAllCaps(false);
        addNote.setTextColor(SURFACE);
        addNote.setBackgroundTintList(android.content.res.ColorStateList.valueOf(GOLD));
        addNote.setMinHeight(dp(activity,48));
        addNote.setVisibility(View.GONE);
        addNote.setEnabled(false);
        LinearLayout.LayoutParams noteParams=new LinearLayout.LayoutParams(-1,-2);
        noteParams.topMargin=dp(activity,8);
        content.addView(addNote,noteParams);
        final TextView retry=addText(activity,content,"Reintentar definición",14,GOLD,true,8);
        retry.setMinHeight(dp(activity,42));
        retry.setGravity(Gravity.CENTER_VERTICAL);
        retry.setVisibility(View.GONE);
        String local=WordMeaning.oneWord(query)?WordMeaning.local(query):null;
        if(local!=null){
            addText(activity,content,"Glosario local · orientativo",14,GOLD,true,16);
            addText(activity,content,local,15,TEXT,false,5);
        }
        addText(activity,content,"Fuentes de consulta",16,GOLD,true,16);
        addText(activity,content,"Wikipedia y Wikcionario reciben solo la expresión seleccionada.",12,MUTED,false,5);
        final ScrollView scroll=new ScrollView(activity);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(activity)
            .setTitle("Definición y fuentes")
            .setView(scroll)
            .setNegativeButton("Cerrar",(d,w)->d.dismiss())
            .create();
        final Runnable[] cancellation=new Runnable[1];
        final String[] definition=new String[1];
        final boolean[] saving={false};
        addNote.setOnClickListener(v->{
            if(saving[0]||target==null||definition[0]==null||definition[0].trim().isEmpty())return;
            saving[0]=true;
            addNote.setEnabled(false);
            addNote.setText("Guardando anotación…");
            dialog.setCancelable(false);
            if(dialog.getButton(DialogInterface.BUTTON_NEGATIVE)!=null)
                dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setEnabled(false);
            DefinitionAnnotation.save(activity,target,definition[0],error->{
                if(!dialog.isShowing()||activity.isFinishing()||activity.isDestroyed())return;
                if(error==null){
                    Toast.makeText(activity,"Definición guardada como anotación.",Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                }else{
                    saving[0]=false;
                    addNote.setEnabled(true);
                    addNote.setText("Añadir como anotación");
                    dialog.setCancelable(true);
                    if(dialog.getButton(DialogInterface.BUTTON_NEGATIVE)!=null)
                        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setEnabled(true);
                    Toast.makeText(activity,error,Toast.LENGTH_LONG).show();
                }
            });
        });
        final Runnable request=()->{
            if(cancellation[0]!=null)cancellation[0].run();
            retry.setVisibility(View.GONE);
            definition[0]=null;
            addNote.setEnabled(false);
            addNote.setVisibility(View.GONE);
            aiResult.setText("Consultando el significado…");
            cancellation[0]=requester.request(activity,query,passage,
                (answer,provider,error)->{
                    if(!dialog.isShowing()||activity.isFinishing()||activity.isDestroyed())return;
                    if(error!=null||answer==null||answer.trim().isEmpty()){
                        aiResult.setText("No se pudo obtener la definición de IA. "+(error!=null?error:"Respuesta vacía."));
                        retry.setVisibility(View.VISIBLE);
                    }else{
                        aiResult.setText(answer);
                        definition[0]=answer;
                        if(target!=null){
                            addNote.setVisibility(View.VISIBLE);
                            addNote.setEnabled(true);
                        }
                        aiSource.setText((passage.getHasContext()?"Interpretación del pasaje":"Definición general (sin contexto)")+
                            " · "+provider+" · Generada por IA, no es una cita de Wikipedia.");
                    }
                });
        };
        retry.setOnClickListener(v->request.run());
        dialog.setOnDismissListener(ignored->{if(cancellation[0]!=null)cancellation[0].run();});
        String catholic=WordMeaning.oneWord(query)?WordMeaning.catholicArticleUrl(query):null;
        if(catholic!=null){
            addLink(activity,content,"Enciclopedia Católica · Abrir artículo",catholic,dialog,delegate,GOLD);
        } else {
            addText(activity,content,"Enciclopedia Católica: no hay un artículo verificado para este término.",12,MUTED,false,10);
        }
        addLink(activity,content,"Wikipedia · Buscar «"+query+"»",
            WordMeaning.wikipediaSearchUrl(query),dialog,delegate,GOLD);
        addLink(activity,content,"Wikcionario · Buscar «"+query+"»",
            WordMeaning.wiktionarySearchUrl(query),dialog,delegate,GOLD);
        if(geminiEnabled){
            TextView ai=addText(activity,content,"✦ Explicar esta expresión en su pasaje con IA",14,GOLD,true,12);
            ai.setMinHeight(dp(activity,48));
            ai.setGravity(Gravity.CENTER_VERTICAL);
            ai.setOnClickListener(v->{dialog.dismiss();delegate.explainWithGemini(query);});
        }
        // Medida segura: nunca acceder a LayoutParams sin comprobar que existe.
        // El contenido es desplazable incluso cuando la ventana se limita a
        // una fracción de la altura del teléfono.
        dialog.setOnShowListener(ignored->{
            try{
                paint(activity,dialog,SURFACE,TEXT,GOLD);
                int width=(int)(activity.getResources().getDisplayMetrics().widthPixels*.91f);
                android.view.ViewGroup.LayoutParams lp=scroll.getLayoutParams();
                if(lp!=null){
                    lp.height=Math.min(maxHeight,
                        Math.max(dp(activity,240),content.getMeasuredHeight()));
                    scroll.setLayoutParams(lp);
                }
                if(dialog.getWindow()!=null)dialog.getWindow().setLayout(width,-2);
            }catch(RuntimeException error){
                android.util.Log.e("BibliotecaIADefinir","No se pudo ajustar el tamaño del globo",error);
            }
        });
        try{dialog.show();if(geminiEnabled)request.run();}
        catch(RuntimeException error){
            android.util.Log.e("BibliotecaIADefinir","No se pudo mostrar la definición",error);
            delegate.showError("No se pudo abrir el globo de la definición.");
        }
    }
    private static TextView addText(Activity activity,LinearLayout dest,String text,int sp,
                                    int color,boolean bold,int space){
        TextView label=new TextView(activity);
        label.setText(text);label.setTextSize(sp);label.setTextColor(color);
        if(bold)label.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=dp(activity,space);
        dest.addView(label,lp);
        return label;
    }
    /** Window, title and button: the parts that belong to the system dialog. */
    private static void paint(Activity activity,AlertDialog dialog,int surface,int text,int accent){
        if(dialog.getWindow()!=null){
            android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();
            shape.setColor(surface);
            shape.setCornerRadius(dp(activity,20));
            dialog.getWindow().setBackgroundDrawable(shape);
        }
        int id=activity.getResources().getIdentifier("alertTitle","id","android");
        android.view.View title=id==0?null:dialog.findViewById(id);
        if(title instanceof TextView)((TextView)title).setTextColor(text);
        Button close=dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
        if(close!=null)close.setTextColor(accent);
    }
    private static void addLink(Activity activity,LinearLayout content,String label,String uri,
                                AlertDialog dialog,Delegate delegate,int accent){
        TextView link=addText(activity,content,label,15,accent,true,12);
        link.setMinHeight(dp(activity,48));
        link.setGravity(Gravity.CENTER_VERTICAL);
        link.setContentDescription(label);
        link.setOnClickListener(v->{
            dialog.dismiss();
            delegate.openExternal(uri);
        });
    }
    private static int dp(Activity a,float n){
        return (int)(a.getResources().getDisplayMetrics().density*n+0.5f);
    }
}
