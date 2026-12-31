package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A bounded, read-only view over the exact admitted member list. Browsing
 * never decodes a member, extracts anything, or chooses a destination. */
final class NexusArchiveInspection {
    private static final int PAGE=36;
    private static final int ALL=0, FILES=1, FOLDERS=2;

    record Row(String path, boolean folder, long bytes, NexusArchiveFolderExtraction.MemberPin member) {}
    record Page(List<Row> rows,int next) {}

    static Page page(NexusArchiveSession.Plan plan,int start,int filter,String query,BooleanSupplier cancelled){
        int total=Math.addExact(plan.directories.size(),plan.files.size());
        if(start<0||start>total||filter<ALL||filter>FOLDERS)throw new IllegalArgumentException("Invalid archive page");
        List<Row> visible=new ArrayList<>(PAGE);
        final String needle=searchForm(query.trim());
        int next=-1;
        if(plan.paged){
            if(cancelled.getAsBoolean())return new Page(List.of(),-1);
            List<NexusZipExtraction.Roster.Row> page=plan.inspectionPage(start,filter,needle,PAGE+1);
            for(var row:page){
                if(cancelled.getAsBoolean())return new Page(List.of(),-1);
                if(visible.size()==PAGE){next=row.position();break;}
                visible.add(new Row(literal(row.path()),row.folder(),row.length(),row.folder()?null:
                    new NexusArchiveFolderExtraction.MemberPin(plan.format,row.path(),row.length(),row.crc())));
            }
            return new Page(List.copyOf(visible),next);
        }
        for(int i=start;i<total;i++){
            if(cancelled.getAsBoolean())return new Page(List.of(),-1);
            final boolean folder=i<plan.directories.size();
            if((filter==FILES&&folder)||(filter==FOLDERS&&!folder))continue;
            final NexusArchiveSession.Member file=folder?null:plan.files.get(i-plan.directories.size());
            final String original=folder?plan.directories.get(i):file.originalPath;
            if(!needle.isEmpty()&&!searchForm(original).contains(needle))continue;
            if(visible.size()==PAGE){next=i;break;}
            visible.add(new Row(literal(original),folder,folder?0:file.length,
                folder?null:new NexusArchiveFolderExtraction.MemberPin(plan.format,original,file.length,file.crc)));
        }
        return new Page(List.copyOf(visible),next);
    }

    private static String searchForm(String path){
        return Normalizer.normalize(path,Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /** Bidi controls and path-layout characters are not screen directions. */
    static String literal(String path){
        StringBuilder text=new StringBuilder(path.length());
        path.codePoints().forEach(cp->{
            int type=Character.getType(cp);
            if(Character.isISOControl(cp)||type==Character.FORMAT||type==Character.LINE_SEPARATOR||type==Character.PARAGRAPH_SEPARATOR)
                text.append(String.format(Locale.ROOT,"\\u{%04X}",cp));
            else text.appendCodePoint(cp);
        });
        return text.toString();
    }

    private static int dp(Activity activity,int value){
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,value,activity.getResources().getDisplayMetrics()));
    }

    static void show(Activity activity,NexusArchiveSession.Plan plan,Executor worker,Runnable extract,Runnable flat,
                     Consumer<NexusArchiveFolderExtraction.MemberPin> selected){
        show(activity,plan,worker,extract,flat,selected,()->{});
    }
    static void show(Activity activity,NexusArchiveSession.Plan plan,Executor worker,Runnable extract,Runnable flat,
                     Consumer<NexusArchiveFolderExtraction.MemberPin> selected,Runnable release){
        show(activity,"Inspect archive",plan,worker,extract,flat,selected,release,null,()->{},null);
    }
    static void readOnly(Activity activity,String title,NexusArchiveSession.Plan plan,Executor worker,
                         Runnable rating,Runnable release,Runnable interaction){
        show(activity,title,plan,worker,null,null,null,release,rating,interaction,null);
    }
    static void selectMultiple(Activity activity,NexusArchiveSession.Plan plan,Executor worker,
            Consumer<List<NexusArchiveFolderExtraction.MemberPin>> selected,Runnable release){
        show(activity,"Select archive files",plan,worker,null,null,null,release,null,()->{},selected);
    }
    private static void show(Activity activity,String title,NexusArchiveSession.Plan plan,Executor worker,Runnable extract,Runnable flat,
                     Consumer<NexusArchiveFolderExtraction.MemberPin> selected,Runnable release,Runnable rating,Runnable interaction,
                     Consumer<List<NexusArchiveFolderExtraction.MemberPin>> multiple){
        LinearLayout body=new LinearLayout(activity);
        body.setPadding(dp(activity,18),dp(activity,8),dp(activity,18),0);
        body.setOrientation(LinearLayout.VERTICAL);
        TextView summary=new TextView(activity);
        summary.setText(plan.files.size()+" files · "+plan.directories.size()+" folders · "+
            android.text.format.Formatter.formatFileSize(activity,plan.bytes)+" expanded");
        body.addView(summary);
        LinearLayout tools=new LinearLayout(activity);
        EditText search=new EditText(activity);
        search.setHint("Find a path");search.setSingleLine(true);search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(256)});
        tools.addView(search,new LinearLayout.LayoutParams(0,-2,1));
        Button find=new Button(activity);find.setText("Find");tools.addView(find);
        body.addView(tools);
        Spinner filter=new Spinner(activity);
        ArrayAdapter<String> kinds=new ArrayAdapter<>(activity,android.R.layout.simple_spinner_item,
            List.of("All members","Files only","Folders only"));
        kinds.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        filter.setAdapter(kinds);body.addView(filter);
        TextView status=new TextView(activity);body.addView(status);
        ListView list=new ListView(activity);
        int height=activity.getResources().getDisplayMetrics().heightPixels;
        body.addView(list,new LinearLayout.LayoutParams(-1,Math.min(dp(activity,320),Math.max(dp(activity,120),height/3))));
        LinearLayout controls=new LinearLayout(activity);
        Button previous=new Button(activity);previous.setText("Previous");
        Button next=new Button(activity);next.setText("Next");
        controls.addView(previous);controls.addView(next);body.addView(controls);
        AlertDialog.Builder draft=new AlertDialog.Builder(activity).setTitle(title).setView(body)
            .setNegativeButton("Close",null);
        if(multiple!=null)draft.setPositiveButton("Extract selected (0)",null);
        else if(extract!=null)draft.setPositiveButton("Extract to folder",(dialog,which)->extract.run());
        if(flat!=null)draft.setNeutralButton("Add to Library",(dialog,which)->flat.run());
        else if(rating!=null)draft.setNeutralButton("Rating",null);
        AlertDialog dialog=draft.create();
        AtomicInteger generation=new AtomicInteger();
        ArrayDeque<Integer> back=new ArrayDeque<>();
        java.util.LinkedHashMap<String,NexusArchiveFolderExtraction.MemberPin> marked=new java.util.LinkedHashMap<>();
        Runnable updateSelection=()->{
            if(multiple==null)return;
            Button action=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if(action!=null){action.setText("Extract selected ("+marked.size()+")");action.setEnabled(!marked.isEmpty());}
        };
        class Navigation{
            int offset=0, forward=-1;
            String query="";
            void reset(){
                back.clear();offset=0;query=search.getText().toString();read();
            }
            void read(){
                int request=generation.incrementAndGet();
                int start=offset, selection=Math.max(ALL,filter.getSelectedItemPosition());
                String key=query;
                previous.setEnabled(false);next.setEnabled(false);list.setEnabled(false);status.setText("Reading member paths…");
                worker.execute(()->{
                    Page result;
                    try(java.io.Closeable borrow=plan.retain()){
                        result=page(plan,start,selection,key,()->generation.get()!=request);
                    }catch(Exception unavailable){
                        activity.runOnUiThread(()->{if(generation.get()==request&&dialog.isShowing())status.setText("Archive roster unavailable");});return;
                    }
                    activity.runOnUiThread(()->{
                        if(generation.get()!=request||!dialog.isShowing()||activity.isDestroyed())return;
                        forward=result.next();
                        status.setText(result.rows().isEmpty()?"No matching paths":
                            "Page "+(back.size()+1)+" · "+result.rows().size()+" shown"+
                                (forward>=0?" · more available":" · end"));
                        list.setAdapter(new ArrayAdapter<Row>(activity,android.R.layout.simple_list_item_1,result.rows()){
                            @Override public View getView(int index,View old,ViewGroup parent){
                                TextView view=old instanceof TextView?(TextView)old:new TextView(activity);
                                Row row=getItem(index);
                                view.setPadding(dp(activity,8),dp(activity,10),dp(activity,8),dp(activity,10));
                                view.setTextDirection(View.TEXT_DIRECTION_LTR);
                                view.setEllipsize(TextUtils.TruncateAt.END);view.setMaxLines(4);
                                view.setText((row.folder()?"Folder · ":multiple!=null?(marked.containsKey(row.member().getPath())?"☑ ":"☐ "):"File · ")+row.path()+
                                    (row.folder()?"":"\n"+android.text.format.Formatter.formatFileSize(activity,row.bytes())));
                                return view;
                            }
                        });
                        list.setOnItemClickListener((parent,view,index,id)->{
                            if(generation.get()!=request)return;
                            Row row=result.rows().get(index);
                            if(row.member()==null)return;
                            if(multiple!=null){
                                String path=row.member().getPath();
                                if(marked.containsKey(path))marked.remove(path);else marked.put(path,row.member());
                                ((android.widget.BaseAdapter)list.getAdapter()).notifyDataSetChanged();
                                updateSelection.run();return;
                            }
                            if(selected==null)return;
                            new AlertDialog.Builder(activity).setTitle("Extract only this file?")
                                .setMessage(row.path()+"\n"+
                                    android.text.format.Formatter.formatFileSize(activity,row.bytes())+
                                    "\nChoose the destination folder. The original archive is kept.")
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Choose folder",(whichDialog,which)->{
                                    if(generation.get()==request&&!activity.isFinishing()&&!activity.isDestroyed()){
                                        dialog.dismiss();
                                        selected.accept(row.member());
                                    }
                                }).show();
                        });
                        list.setEnabled(true);
                        previous.setEnabled(!back.isEmpty());next.setEnabled(forward>=0);
                    });
                });
            }
        }
        Navigation navigation=new Navigation();
        dialog.setOnDismissListener(ignored->{generation.incrementAndGet();release.run();});
        find.setOnClickListener(v->{interaction.run();navigation.reset();});
        search.setOnEditorActionListener((v,action,event)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH)return false;
            interaction.run();navigation.reset();return true;
        });
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            @Override public void onNothingSelected(AdapterView<?> parent){}
            @Override public void onItemSelected(AdapterView<?> parent,View item,int position,long id){
                if(dialog.isShowing())navigation.reset();
            }
        });
        previous.setOnClickListener(v->{if(!back.isEmpty()){interaction.run();navigation.offset=back.pop();navigation.read();}});
        next.setOnClickListener(v->{if(navigation.forward>=0){
            interaction.run();back.push(navigation.offset);navigation.offset=navigation.forward;navigation.read();
        }});
        dialog.show();
        if(multiple!=null){
            updateSelection.run();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(marked.isEmpty())return;
                List<NexusArchiveFolderExtraction.MemberPin> exact=List.copyOf(marked.values());
                dialog.dismiss();multiple.accept(exact);
            });
        }
        if(rating!=null)dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->rating.run());
        navigation.read();
    }
}
