use asterion_store::{scene, session::Session, Result};
use minifb::{InputCallback, Key, MouseButton, MouseMode, Window, WindowOptions};
use asterion_store::scene::{desktop_prompt::Prompt,desktop_author::DraftEditor};
use serde_json::json;
use std::{cell::RefCell,rc::Rc,collections::{HashSet,VecDeque}};

// Native event callbacks preserve presses released before the next rendered
// frame. Polling only the final key state loses fast Enter, Tab and function
// keys on complex documents. Keep text and commands in their original order.
#[derive(Clone,Copy,Debug)]
struct KeyPress{key:Key,ctrl:bool,shift:bool}
#[derive(Clone,Copy,Debug)]
enum InputEvent{Text(char),Press(KeyPress)}
#[derive(Default)]
struct InputQueue{events:VecDeque<InputEvent>,held:HashSet<Key>,overflow:bool}
#[derive(Default)]
struct InputBatch{text:Vec<char>,command:Option<KeyPress>}
impl InputQueue{
    fn push(&mut self,event:InputEvent){
        if self.events.len()<65_536{self.events.push_back(event);}else{self.overflow=true;}
    }
    fn press(&mut self,key:Key,down:bool){
        if !down{self.held.remove(&key);return;}
        let first=self.held.insert(key);
        if !first&&!matches!(key,Key::Backspace|Key::Delete|Key::Left|Key::Right|Key::Up|Key::Down|Key::A|Key::D){return;}
        let ctrl=self.held.contains(&Key::LeftCtrl)||self.held.contains(&Key::RightCtrl);
        let shift=self.held.contains(&Key::LeftShift)||self.held.contains(&Key::RightShift);
        self.push(InputEvent::Press(KeyPress{key,ctrl,shift}));
    }
    fn batch(&mut self,text_mode:bool)->InputBatch{
        let mut batch=InputBatch::default();
        while let Some(event)=self.events.pop_front(){
            match event{
                InputEvent::Text(ch)=>if text_mode{batch.text.push(ch);},
                InputEvent::Press(p)=>{
                    let command=if text_mode{
                        matches!(p.key,Key::Escape|Key::Enter|Key::NumPadEnter|Key::Tab|Key::Backspace|Key::Delete|Key::Left|Key::Right|Key::Home|Key::End|Key::Up|Key::Down)||(p.ctrl&&p.key==Key::A)
                    }else{
                        matches!(p.key,Key::Escape|Key::Enter|Key::NumPadEnter|Key::Tab|Key::F2|Key::F4|Key::F5|Key::F6|Key::F7|Key::Equal|Key::Minus|Key::Space|Key::Left|Key::Right|Key::A|Key::D)
                    };
                    if command{batch.command=Some(p);break;}
                }
            }
        }
        batch
    }
}
struct NativeInput(Rc<RefCell<InputQueue>>);
impl InputCallback for NativeInput{
    fn add_char(&mut self,value:u32){
        if let Some(ch)=char::from_u32(value).filter(|c|!c.is_control()){
            let mut queue=self.0.borrow_mut();
            if !queue.held.contains(&Key::LeftCtrl)&&!queue.held.contains(&Key::RightCtrl){queue.push(InputEvent::Text(ch));}
        }
    }
    fn set_key_state(&mut self,key:Key,down:bool){self.0.borrow_mut().press(key,down);}
}
use std::{
    path::PathBuf,
    sync::atomic::AtomicBool,
    time::{Duration, Instant},
};
fn main() -> Result<()> {
    let mut args = std::env::args_os().skip(1);
    let path = PathBuf::from(
        args.next()
            .ok_or("Usage: asterion-studio FILE [--new ID] [--dep FILE] [--edit] [--wasm] [--inspect]")?,
    );
    let mut deps = vec![];
    let mut edit = false;
    let mut wasm = false;
    let mut new_id = None;
    let mut reading = true;
    while let Some(arg) = args.next() {
        match arg.to_str() {
            Some("--edit") => edit = true,
            Some("--inspect") => reading = false,
            Some("--new") => {
                if new_id.is_some() {
                    return Err("duplicate --new option".into());
                }
                new_id = Some(args.next().ok_or("missing package ID")?);
                edit = true;
            }
            Some("--wasm") => wasm = true,
            Some("--dep") => deps.push(args.next().ok_or("missing dependency file")?.into()),
            _ => return Err("unknown host option".into()),
        }
    }
    if let Some(id) = new_id {
        asterion_store::Package::create_blank(
            &path,
            id.to_str().ok_or("E_TYPE: package identity encoding")?,
            "intelligence",
        )?;
    }
    let mut session = Session::open(&path, &deps, edit, wasm)?;
    session.reading = reading;
    if reading {session.reading_home()?;}
    let cancel = AtomicBool::new(false);
    let (mut width, mut height) = (920, 560);
    let mut win = Window::new(
        "Asterion Studio",
        width,
        height,
        WindowOptions {
            resize: true,
            ..Default::default()
        },
    )?;
    win.set_target_fps(60);
    let input=Rc::new(RefCell::new(InputQueue::default()));
    win.set_input_callback(Box::new(NativeInput(input.clone())));
    let mut prompt:Option<Prompt>=None;
    let mut file_action:Option<&str>=None;
    let mut draft:Option<DraftEditor>=None;
    let mut message:Option<String>=None;
    let mut frame = scene::render(&session, width as u32, height as u32, &cancel)?;
    let mut buffer = vec![0; width * height];
    let mut dirty = true;
    let mut keyboard_focus:Option<usize>=None;
    let mut down = false;
    let mut press = None;
    let mut transport = None;
    let mut audio_checked = false;
    let mut last = Instant::now();
    while win.is_open() {
        let batch=input.borrow_mut().batch(prompt.is_some());
        let pressed=|key|batch.command.is_some_and(|p|p.key==key||(key==Key::Enter&&p.key==Key::NumPadEnter));
        let ctrl=batch.command.is_some_and(|p|p.ctrl);
        let shift=batch.command.is_some_and(|p|p.shift);
        if std::mem::take(&mut input.borrow_mut().overflow){message=Some("Input queue capacity was exceeded; review the last edit.".to_owned());dirty=true;}
        if prompt.is_none()&&draft.is_none()&&pressed(Key::Escape){break;}
        let size = win.get_size();
        if size.0 < 260 || size.1 < 200 || size.0.saturating_mul(size.1) > 4_194_304 {
            win.update();
            continue;
        }
        if size != (width, height) {
            (width, height) = size;
            dirty = true
        }
        let mut event = None;
        if let Some(p)=prompt.as_mut(){
            let mut changed=!batch.text.is_empty()||batch.command.is_some();
            for ch in batch.text{p.insert(ch);}
            let mut command=None;
            if pressed(Key::Escape){command=Some("cancel");}
            else if pressed(Key::Enter){
                if shift{p.insert('\n');}else{command=Some("apply");}
            }else if pressed(Key::Tab){p.change_field(if shift{-1}else{1});}
            else if ctrl&&pressed(Key::A){p.select_all();}
            else{
                if pressed(Key::Backspace){p.backspace();}
                if pressed(Key::Delete){p.delete();}
                if pressed(Key::Left){p.move_cursor(-1);}
                if pressed(Key::Right){p.move_cursor(1);}
                if pressed(Key::Home){p.home();}
                if pressed(Key::End){p.end();}
                if pressed(Key::Up){p.choose(-1);}
                if pressed(Key::Down){p.choose(1);}
            }
            let mouse=win.get_mouse_down(MouseButton::Left);
            if mouse&&!down{press=win.get_mouse_pos(MouseMode::Discard);}
            if !mouse&&down{
                changed=true;
                if let (Some((ax,ay)),Some((bx,by)))=(press.take(),win.get_mouse_pos(MouseMode::Discard)){
                    if let Some(q)=scene::gesture(&frame.hits,[ax,ay],[bx,by]){
                        match q["method"].as_str(){
                            Some("promptApply")=>command=Some("apply"),
                            Some("promptCancel")=>command=Some("cancel"),
                            Some("promptPrevious")=>p.change_field(-1),
                            Some("promptNext")=>p.change_field(1),
                            Some("promptChoicePrevious")=>p.choose(-1),
                            Some("promptChoiceNext")=>p.choose(1),
                            Some("promptFocus")=>p.end(),
                            _=>()
                        }
                    }
                }
            }
            down=mouse;
            if command==Some("apply"){
                let applied=p.request().and_then(|q|{
                    if let Some(d)=draft.as_mut(){d.apply_fields(&q).map(|_|json!({}))}
                    else if let Some(method)=file_action{
                        let path=q["values"]["path"].as_str().filter(|x|!x.trim().is_empty()).ok_or("Enter a destination file path")?;
                        let mut request=json!({"method":method,"expected":q["expected"],"path":path});
                        if method=="instantiateTemplate"{
                            request["id"]=q["values"]["id"].clone();
                            let check=json!({"method":"templateCheck","expected":q["expected"],"id":request["id"]});
                            session.request(&check,&cancel)?;
                        }
                        session.request(&request,&cancel)
                    }else{session.request(&q,&cancel)}
                });
                match applied{
                    Ok(_)=>{prompt=None;message=file_action.take().map(|_|"Destination created successfully; the source document is unchanged.".to_owned());},
                    Err(e)=>p.error=Some(e.to_string()),
                }
            }else if command==Some("cancel"){prompt=None;file_action=None;message=None;}
            dirty|=changed;
        }else if draft.is_some(){
            if pressed(Key::Escape){draft=None;keyboard_focus=None;dirty=true;}
            else{
                if pressed(Key::Tab){
                    let indexes=frame.semantics.iter().enumerate().filter(|(_,n)|n.action.is_some()).map(|(i,_)|i).collect::<Vec<_>>();
                    if !indexes.is_empty(){
                        let at=keyboard_focus.and_then(|k|indexes.iter().position(|v|*v==k));
                        let backwards=shift;
                        let next=match at{None=>if backwards{indexes.len()-1}else{0},Some(i)=>if backwards{(i+indexes.len()-1)%indexes.len()}else{(i+1)%indexes.len()}};
                        keyboard_focus=Some(indexes[next]);dirty=true;
                    }
                }
                if pressed(Key::Enter){event=keyboard_focus.and_then(|i|frame.semantics.get(i)).and_then(|n|n.action.clone());}
                let mouse=win.get_mouse_down(MouseButton::Left);
                if mouse&&!down{press=win.get_mouse_pos(MouseMode::Discard);}
                if !mouse&&down{if let (Some((ax,ay)),Some((bx,by)))=(press.take(),win.get_mouse_pos(MouseMode::Discard)){
                    event=scene::gesture(&frame.hits,[ax,ay],[bx,by]);
                }}
                down=mouse;
                if let Some(q)=event{
                    match q["method"].as_str(){
                        Some("draftCancel")=>draft=None,
                        Some("draftSave")=>match draft.as_ref().unwrap().commit(&mut session,&cancel){
                            Ok(_)=>{draft=None;message=None;},
                            Err(e)=>draft.as_mut().unwrap().error=Some(e.to_string()),
                        },
                        _=>{let d=draft.as_mut().unwrap();match d.action(&q){
                            Ok(p)=>prompt=p,Err(e)=>d.error=Some(e.to_string()),
                        }}
                    }
                    keyboard_focus=None;dirty=true;
                }
            }
        }else if pressed(Key::F6)||pressed(Key::F7){
            let template=pressed(Key::F7);
            let mut fields=vec![json!({"name":"path","label":"Destination file path (must not exist)","value":"","kind":"text"})];
            if template{fields.push(json!({"name":"id","label":"New independent package identity","value":"","kind":"text"}));}
            prompt=Prompt::from_receipt(&json!({"editorPrompt":{"title":if template{"Instantiate independent template"}else{"Save document copy"},"node":"hostFile","revision":session.revision,"fields":fields}}))?;
            file_action=Some(if template{"instantiateTemplate"}else{"saveAs"});session.playing=false;message=None;dirty=true;
        }else if pressed(Key::F4)||pressed(Key::F5){
            match DraftEditor::open(&session,pressed(Key::F5)){
                Ok(d)=>{draft=Some(d);session.playing=false;keyboard_focus=None;message=None;},
                Err(e)=>message=Some(e.to_string()),
            }dirty=true;
        }else{
        if pressed(Key::Tab){
            let indexes=frame.semantics.iter().enumerate().filter(|(_,n)|n.action.is_some()).map(|(i,_)|i).collect::<Vec<_>>();
            if !indexes.is_empty(){
                let at=keyboard_focus.and_then(|k|indexes.iter().position(|v|*v==k));
                let backwards=shift;
                let next=match at{None=>if backwards{indexes.len()-1}else{0},Some(i)=>if backwards{(i+indexes.len()-1)%indexes.len()}else{(i+1)%indexes.len()}};
                keyboard_focus=Some(indexes[next]);dirty=true;
            }
        }
        if pressed(Key::Enter){
            if let Some(n)=keyboard_focus.and_then(|i|frame.semantics.get(i)){
                event=n.action.clone();keyboard_focus=None;
            }
        }
        for (key,delta) in [(Key::Equal,10),(Key::Minus,-10)]{
            if pressed(key){
                event=Some(json!({"method":"textScale","percent":(session.text_scale as i32+delta).clamp(75,200)}));
            }
        }
        if let Some((_, dy)) = win.get_scroll_wheel() {
            if let Some(pan)=frame.hits.iter().find(|h|h.action["method"]=="workspacePan"){
                let offset=pan.action["offset"].as_i64().unwrap_or(0);
                let max=pan.action["max"].as_i64().unwrap_or(0);
                event=Some(json!({"method":"workspaceScroll","expected":session.revision,"offset":(offset+if dy<0.{110}else{-110}).clamp(0,max)}));
            }else{
            session.scroll = session
                .scroll
                .saturating_add_signed(if dy < 0. { 1 } else { -1 })
                .min(
                    session.manifest["objects"]
                        .as_object()
                        .map_or(0, |m| m.len())
                        + session.manifest["embedded"]
                            .as_object()
                            .map_or(0, |m| m.len()),
                );
            dirty = true
            }
        }
        let mouse = win.get_mouse_down(MouseButton::Left);
        if mouse && !down {
            press = win.get_mouse_pos(MouseMode::Discard);
        }
        if !mouse && down {
            if let (Some((ax, ay)), Some((bx, by))) =
                (press.take(), win.get_mouse_pos(MouseMode::Discard))
            {
                event = scene::gesture(&frame.hits, [ax, ay], [bx, by]);
            }
        }
        down = mouse;
        if pressed(Key::F2) {
            event = Some(json!({"method":"presentation","mode":if session.reading {"inspect"} else {"read"}}));
        }
        if pressed(Key::Space) {
            event = Some(json!({"method":"toggle"}));
        }
        for (key,next) in [(Key::Right,true),(Key::Left,false)] {
            if pressed(key) {
                let page = frame.hits.iter().find(|h|h.action["method"]=="publicationPage" &&
                    h.action["page"].as_u64().is_some_and(|p|if next{p>session.publication_page as u64}else{p<session.publication_page as u64}));
                if let Some(hit)=page{event=Some(hit.action.clone());}
                else if !session.reading || !session.package.object(&session.revision,&session.selected).is_ok_and(|o|
                    matches!(o["value"]["kind"].as_str(),Some("publication"|"page"))) {
                    event=Some(json!({"method":"tick","tick":if next{session.tick.wrapping_add(1)}else{session.tick.saturating_sub(1)}}));
                }
            }
        }
        for (key, step) in [(Key::A, -0.12), (Key::D, 0.12)] {
            if pressed(key) {
                session.yaw += step;
                dirty = true
            }
        }
        if let Some(q) = event {
            match session.request(&q, &cancel) {
                Ok(receipt) => {
                    prompt=Prompt::from_receipt(&receipt)?;
                    if prompt.is_some(){session.playing=false;}
                    message=None;dirty=true;keyboard_focus=None;
                },
                Err(e) => {eprintln!("{e}");message=Some(e.to_string());dirty=true;},
            }
        }
        }
        if !session.playing {
            transport = None;
            audio_checked = false;
        }
        if session.playing && !audio_checked {
            audio_checked = true;
            match asterion_store::playback::Playback::start(&session) {
                Ok(device) => transport = device,
                Err(e) => eprintln!("Audio device: {e}"),
            }
        }
        if let Some(device) = &mut transport {
            let tick = device.pump(&session)?;
            if tick != session.tick {
                session.tick = tick;
                dirty = true
            }
        } else if session.playing && last.elapsed() >= Duration::from_millis(50) {
            session.tick = session.clock_tick(session.tick.wrapping_add(1))?;
            last = Instant::now();
            dirty = true
        }
        if dirty {
            frame = scene::render(&session, width as u32, height as u32, &cancel)?;
            if let Some(d)=&draft{d.render(&mut session,&mut frame,&cancel)?;}
            if let Some(p)=&prompt{p.render(&mut frame);}
            else if let Some(m)=&message{asterion_store::scene::desktop_prompt::message(&mut frame,m);}
            let title = if session.reading {
                format!("{} · Asterion",session.presentation_title())
            } else {
                format!("{} · {} · Asterion Studio",session.manifest["id"].as_str().unwrap_or("Package"),session.selected)
            };
            let title=if draft.is_some(){format!("{title} · Workspace authoring")}else if session.writable{format!("{title} · F4 Edit / F5 New workspace / F6 Copy / F7 Template")}else{title};
            win.set_title(&title);
            if let Some(n)=keyboard_focus.and_then(|i|frame.semantics.get(i)){
                let [x,y,w,h]=n.rect.map(|v|v.round().max(0.) as usize);
                let data=frame.pixels.data_mut();
                for yy in y..y.saturating_add(h).min(height){
                    for xx in x..x.saturating_add(w).min(width){
                        if yy<y+2||yy+2>=y+h||xx<x+2||xx+2>=x+w{
                            let at=(yy*width+xx)*4;
                            data[at..at+4].copy_from_slice(&[215,145,55,255]);
                        }
                    }
                }
            }
            buffer.clear();
            buffer.extend(
                frame
                    .pixels
                    .data()
                    .chunks_exact(4)
                    .map(|p| u32::from_be_bytes([0, p[0], p[1], p[2]])),
            );
            dirty = false;
        }
        win.update_with_buffer(&buffer, width, height)?;
    }
    Ok(())
}

#[cfg(test)]
mod input_tests{
    use super::*;
    fn tap(callback:&mut NativeInput,key:Key){callback.set_key_state(key,true);callback.set_key_state(key,false);}
    #[test]
    fn short_file_action_key_survives_release_before_render(){
        let input=Rc::new(RefCell::new(InputQueue::default()));let mut callback=NativeInput(input.clone());
        tap(&mut callback,Key::F7);
        assert!(input.borrow().held.is_empty());
        assert_eq!(input.borrow_mut().batch(false).command.unwrap().key,Key::F7);
        assert!(input.borrow_mut().batch(false).command.is_none());
    }
    #[test]
    fn fast_template_form_preserves_text_tab_and_apply_order(){
        let input=Rc::new(RefCell::new(InputQueue::default()));let mut callback=NativeInput(input.clone());
        let mut prompt=Prompt::from_receipt(&json!({"editorPrompt":{"title":"Template","node":"hostFile","revision":"source",
            "fields":[{"name":"path","label":"Destination","kind":"text","value":""},
                      {"name":"id","label":"Identity","kind":"text","value":""}]}})).unwrap().unwrap();
        for ch in "build/WindowTemplate.asterion".chars(){callback.add_char(ch as u32);}
        tap(&mut callback,Key::Tab);
        for ch in "WindowTemplate".chars(){callback.add_char(ch as u32);}
        tap(&mut callback,Key::Enter);
        let first=input.borrow_mut().batch(true);
        for ch in first.text{prompt.insert(ch);}
        assert_eq!(first.command.unwrap().key,Key::Tab);prompt.change_field(1);
        let second=input.borrow_mut().batch(true);
        for ch in second.text{prompt.insert(ch);}
        assert_eq!(second.command.unwrap().key,Key::Enter);
        assert_eq!(prompt.request().unwrap()["values"],json!({"path":"build/WindowTemplate.asterion","id":"WindowTemplate"}));
        assert!(input.borrow_mut().batch(true).command.is_none());
    }
    #[test]
    fn modifier_snapshots_and_control_characters_do_not_pollute_fields(){
        let input=Rc::new(RefCell::new(InputQueue::default()));let mut callback=NativeInput(input.clone());
        callback.set_key_state(Key::LeftShift,true);tap(&mut callback,Key::Tab);callback.set_key_state(Key::LeftShift,false);
        callback.set_key_state(Key::LeftCtrl,true);tap(&mut callback,Key::A);callback.add_char('a' as u32);callback.set_key_state(Key::LeftCtrl,false);
        let tab=input.borrow_mut().batch(true).command.unwrap();assert_eq!(tab.key,Key::Tab);assert!(tab.shift);
        let select=input.borrow_mut().batch(true).command.unwrap();assert_eq!(select.key,Key::A);assert!(select.ctrl);
        assert!(input.borrow_mut().batch(true).text.is_empty());
    }
}
