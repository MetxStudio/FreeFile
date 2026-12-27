package com.freefile.tools.richeditor

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.freefile.tools.kit.WorkVerticalScrollbar
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal data class WebEditorState(
    val charCount: Int = 0,
    val lineCount: Int = 1,
    val dirty: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikeThrough: Boolean = false
)

/** 系统 WebView contenteditable 控制器；所有公开操作均投递到主线程执行。 */
internal class RichEditorWebController(
    context: Context,
    private val onState: (WebEditorState) -> Unit,
    private val onFindResult: (current: Int, count: Int) -> Unit,
    private val onReplaceResult: (Int) -> Unit,
    private val onTableResult: (Boolean) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ready = false
    private var destroyed = false
    private var hasContent = false
    private var latestBody = ""
    private var latestReadOnly = true

    val webView = WebView(context)

    private inner class EditorBridge {
        @JavascriptInterface
        fun onState(
            chars: Int,
            lines: Int,
            dirty: Boolean,
            canUndo: Boolean,
            canRedo: Boolean,
            bold: Boolean,
            italic: Boolean,
            underline: Boolean,
            strikeThrough: Boolean
        ) {
            mainHandler.post {
                if (!destroyed) {
                    onState(
                        WebEditorState(
                            chars, lines, dirty, canUndo, canRedo,
                            bold, italic, underline, strikeThrough
                        )
                    )
                }
            }
        }

        @JavascriptInterface
        fun onFindResult(current: Int, count: Int) {
            mainHandler.post { if (!destroyed) onFindResult(current, count) }
        }

        @JavascriptInterface
        fun onReplaceResult(count: Int) {
            mainHandler.post { if (!destroyed) onReplaceResult(count) }
        }

        @JavascriptInterface
        fun onTableResult(success: Boolean) {
            mainHandler.post { if (!destroyed) onTableResult(success) }
        }
    }

    init {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            loadsImagesAutomatically = true
        }
        webView.setBackgroundColor(Color.WHITE)
        webView.isVerticalScrollBarEnabled = false
        webView.isScrollbarFadingEnabled = false
        webView.addJavascriptInterface(EditorBridge(), "RichEditorAndroid")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                ready = true
                if (hasContent) {
                    evaluate("RichEditor.setContent(${quote(latestBody)}, $latestReadOnly)")
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = true
        }
        webView.loadDataWithBaseURL(
            "https://rich-editor.invalid/",
            EDITOR_SHELL,
            "text/html",
            "UTF-8",
            null
        )
    }

    private fun quote(value: String): String = JSONObject.quote(value)

    private fun evaluate(script: String) {
        mainHandler.post {
            if (!destroyed) webView.evaluateJavascript(script, null)
        }
    }

    private fun call(script: String, callback: (String?) -> Unit) {
        mainHandler.post {
            if (destroyed) {
                callback(null)
                return@post
            }
            webView.evaluateJavascript(script) { raw ->
                val value = runCatching {
                    if (raw == null || raw == "null") null else JSONArray("[$raw]").getString(0)
                }.getOrNull()
                callback(value)
            }
        }
    }

    fun setContent(body: String, readOnly: Boolean) {
        latestBody = body
        latestReadOnly = readOnly
        hasContent = true
        if (ready) evaluate("RichEditor.setContent(${quote(body)}, $readOnly)")
    }

    fun setReadOnly(readOnly: Boolean) {
        latestReadOnly = readOnly
        if (ready) evaluate("RichEditor.setReadOnly($readOnly)")
    }

    fun getContent(callback: (String?) -> Unit) {
        if (!ready || !hasContent) {
            mainHandler.post { callback(latestBody) }
        } else {
            call("RichEditor.getContent()", callback)
        }
    }

    fun getPlainText(callback: (String?) -> Unit) {
        if (!ready || !hasContent) {
            mainHandler.post { callback(null) }
        } else {
            call("RichEditor.getText()", callback)
        }
    }

    fun markSaved() = evaluate("RichEditor.markSaved()")

    fun execute(command: String, value: String = "") {
        evaluate("RichEditor.exec(${quote(command)}, ${quote(value)})")
    }

    fun toggleCode() = evaluate("RichEditor.toggleCode()")

    fun insertImage(dataUri: String, displayName: String) {
        evaluate("RichEditor.insertImage(${quote(dataUri)}, ${quote(displayName)})")
    }

    fun insertTable(rows: Int, columns: Int) {
        evaluate("RichEditor.insertTable($rows, $columns)")
    }

    fun editTable(action: String) {
        evaluate("RichEditor.editTable(${quote(action)})")
    }

    fun undo() = evaluate("RichEditor.undo()")

    fun redo() = evaluate("RichEditor.redo()")

    fun findNext(query: String) {
        evaluate("RichEditor.findNext(${quote(query)})")
    }

    fun replace(query: String, replacement: String, replaceAll: Boolean) {
        evaluate(
            "RichEditor.replace(${quote(query)}, ${quote(replacement)}, $replaceAll)"
        )
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        webView.removeJavascriptInterface("RichEditorAndroid")
        webView.stopLoading()
        webView.destroy()
    }
}

/** 完整 HTML 预览。禁用脚本、网络及文件/content 访问，data URI 图片仍可显示。 */
internal class RichEditorPreviewWebView(context: Context) : WebView(context) {
    private var renderedHtml: String? = null

    init {
        settings.javaScriptEnabled = false
        settings.domStorageEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        settings.loadsImagesAutomatically = true
        setBackgroundColor(Color.WHITE)
        isVerticalScrollBarEnabled = false
        isScrollbarFadingEnabled = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = true
        }
    }

    fun render(html: String) {
        if (renderedHtml == html) return
        renderedHtml = html
        loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }
}

/** WebView 系统滑块不支持可靠的触摸拖动，这里同步网页滚动位置并直接 seek。 */
@Composable
internal fun RichWebViewScrollbar(webView: WebView, modifier: Modifier = Modifier) {
    var scrollY by remember { mutableIntStateOf(0) }
    var contentRange by remember { mutableIntStateOf(0) }
    var viewport by remember { mutableIntStateOf(0) }

    fun update() {
        scrollY = webView.scrollY
        contentRange = (webView.contentHeight.toDouble() * webView.scale.toDouble()).roundToInt()
        viewport = webView.height
    }

    DisposableEffect(webView) {
        val listener = View.OnScrollChangeListener { _, _, _, _, _ -> update() }
        webView.setOnScrollChangeListener(listener)
        update()
        onDispose { webView.setOnScrollChangeListener(null) }
    }
    // 页面加载、图片和 contenteditable 输入都会改变内容高度，低频同步这些无滚动事件的变化。
    LaunchedEffect(webView) {
        while (true) {
            update()
            delay(250)
        }
    }

    val maxScroll = (contentRange - viewport).coerceAtLeast(0)
    if (maxScroll <= 0 || viewport <= 0) return
    WorkVerticalScrollbar(
        progress = scrollY.toFloat() / maxScroll,
        thumbFraction = viewport.toFloat() / contentRange.coerceAtLeast(1),
        modifier = modifier,
        onSeek = { fraction ->
            webView.scrollTo(webView.scrollX, (fraction * maxScroll).roundToInt())
            update()
        }
    )
}

private const val EDITOR_SHELL = """<!doctype html>
<html>
<head>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<style>
html,body{margin:0;padding:0;background:#fff;color:#111;min-height:100%;}
body{font-family:sans-serif;font-size:16px;}
#editor{box-sizing:border-box;min-height:100vh;padding:12px;outline:none;overflow-wrap:anywhere;}
#editor[contenteditable="false"]{caret-color:transparent;}
img{max-width:100%;height:auto;}
table{border-collapse:collapse;margin:8px 0;max-width:100%;}
td,th{border:1px solid #888;padding:6px;min-width:32px;vertical-align:top;}
code{background:#eee;padding:1px 3px;border-radius:3px;font-family:monospace;}
.rich-find-match{outline:2px solid #f9a825;outline-offset:1px;}
</style>
</head>
<body><div id="editor" contenteditable="true" spellcheck="false"></div>
<script>
(function(){
'use strict';
var editor=document.getElementById('editor');
var historyStack=[];
var historyIndex=-1;
var historySize=0;
var savedHtml='';
var ignoreInput=false;
var recordTimer=null;
var findQuery='';
var activeNode=null;
var activeStart=-1;
var activeEnd=-1;

function state(command){
try{return document.queryCommandState(command);}catch(e){return false;}
}
function notifyState(){
var text=editor.innerText||'';
try{RichEditorAndroid.onState(
text.length,
text.length?text.split('\n').length:1,
editor.innerHTML!==savedHtml,
historyIndex>0,
historyIndex>=0&&historyIndex<historyStack.length-1,
state('bold'),state('italic'),state('underline'),state('strikeThrough')
);}catch(e){}
}
function notifyFind(current,count){
try{RichEditorAndroid.onFindResult(current,count);}catch(e){}
}
function resetFind(){
findQuery='';activeNode=null;activeStart=-1;activeEnd=-1;notifyFind(0,0);
}
function rebuildHistorySize(){
historySize=0;
for(var i=0;i<historyStack.length;i++)historySize+=historyStack[i].length;
}
function trimHistory(){
while(historyStack.length>50||(historyStack.length>2&&historySize>16*1024*1024)){
var removed=historyStack.shift();
historySize-=removed.length;
historyIndex--;
}
}
function record(){
if(recordTimer){clearTimeout(recordTimer);recordTimer=null;}
var html=editor.innerHTML;
if(historyIndex>=0&&historyStack[historyIndex]===html){notifyState();return;}
historyStack=historyStack.slice(0,historyIndex+1);
historyStack.push(html);
historyIndex=historyStack.length-1;
rebuildHistorySize();
trimHistory();
notifyState();
}
function scheduleRecord(){
if(recordTimer)clearTimeout(recordTimer);
recordTimer=setTimeout(function(){record();},450);
}
function afterChange(){
resetFind();
record();
}
function currentRange(){
var selection=window.getSelection();
if(!selection||selection.rangeCount===0)return null;
var range=selection.getRangeAt(0);
var node=range.commonAncestorContainer;
if(node===editor||editor.contains(node))return range;
return null;
}
function editableRange(){
var range=currentRange();
if(range)return range;
range=document.createRange();
range.selectNodeContents(editor);
range.collapse(false);
return range;
}
function placeCaretAfter(node){
var range=document.createRange();
range.setStartAfter(node);range.collapse(true);
var selection=window.getSelection();selection.removeAllRanges();selection.addRange(range);
}
function closestElement(node,selector){
var element=node&&node.nodeType===1?node:node&&node.parentElement;
if(!element)return null;
var found=element.closest(selector);
return found&&editor.contains(found)?found:null;
}
function makeCell(tag){
var cell=document.createElement(tag||'td');
cell.appendChild(document.createElement('br'));
return cell;
}
function insertNode(node){
var range=editableRange();
range.deleteContents();range.insertNode(node);placeCaretAfter(node);
}
function selectMatch(match){
if(!match)return;
var range=document.createRange();
try{
range.setStart(match.node,match.start);range.setEnd(match.node,match.end);
var selection=window.getSelection();selection.removeAllRanges();selection.addRange(range);
activeNode=match.node;activeStart=match.start;activeEnd=match.end;
var rect=range.getBoundingClientRect();
if(rect.top<0||rect.bottom>window.innerHeight){
var element=match.node.parentElement;
if(element&&element.scrollIntoView)element.scrollIntoView({block:'center'});
}
}catch(e){}
}
function activeMatchIsValid(){
return activeNode&&editor.contains(activeNode)&&activeStart>=0&&
activeNode.nodeValue&&activeNode.nodeValue.substring(activeStart,activeEnd)===findQuery;
}
function eachMatch(query,callback){
var lowerQuery=query.toLowerCase();
var walker=document.createTreeWalker(editor,NodeFilter.SHOW_TEXT,null,false);
var count=0;var node;
while((node=walker.nextNode())){
var parent=node.parentElement;
if(parent&&parent.closest('script,style'))continue;
var value=node.nodeValue||'';
var lower=value.toLowerCase();
var from=0;var index;
while(lowerQuery.length&&(index=lower.indexOf(lowerQuery,from))>=0){
count++;
callback(node,index,index+query.length,count);
from=index+query.length;
}
}
return count;
}
function findNext(query){
if(!query){notifyFind(0,0);return 0;}
if(query!==findQuery)resetFind();
findQuery=query;
if(activeNode&&!editor.contains(activeNode)){activeNode=null;activeStart=-1;activeEnd=-1;}
var first=null;var next=null;var passedActive=activeNode===null;
var count=eachMatch(query,function(node,start,end,position){
var match={node:node,start:start,end:end,position:position};
if(!first)first=match;
if(node===activeNode)passedActive=true;
if(next)return;
if(activeNode===null){
next=match;
}else if(node===activeNode&&start>activeStart){
next=match;
}else if(passedActive&&node!==activeNode){
next=match;
}
});
if(!count){activeNode=null;notifyFind(0,0);return 0;}
if(!next)next=first;
selectMatch(next);
notifyFind(next.position,count);
return count;
}

editor.addEventListener('input',function(){
if(ignoreInput)return;
resetFind();notifyState();scheduleRecord();
});
editor.addEventListener('paste',function(){
setTimeout(function(){if(!ignoreInput)record();},0);
});
document.addEventListener('selectionchange',function(){
if(document.activeElement===editor)notifyState();
});

window.RichEditor={
setContent:function(html,readOnly){
if(recordTimer){clearTimeout(recordTimer);recordTimer=null;}
ignoreInput=true;
editor.innerHTML=html||'';
editor.contentEditable=readOnly?'false':'true';
savedHtml=editor.innerHTML;
historyStack=[savedHtml];historyIndex=0;historySize=savedHtml.length;
resetFind();ignoreInput=false;notifyState();
},
setReadOnly:function(readOnly){
editor.contentEditable=readOnly?'false':'true';notifyState();
},
getContent:function(){return editor.innerHTML;},
getText:function(){return editor.innerText||'';},
markSaved:function(){savedHtml=editor.innerHTML;notifyState();},
exec:function(command,value){
editor.focus();
document.execCommand(command,false,value||null);
afterChange();
},
toggleCode:function(){
var range=currentRange();if(!range)return;
var code=closestElement(range.anchorNode,'code');
if(code){
var parent=code.parentNode;
while(code.firstChild)parent.insertBefore(code.firstChild,code);
parent.removeChild(code);
}else if(!range.collapsed){
var newCode=document.createElement('code');
newCode.appendChild(range.extractContents());range.insertNode(newCode);
placeCaretAfter(newCode);
}else{return;}
afterChange();
},
insertImage:function(dataUri,name){
editor.focus();
var image=document.createElement('img');
image.src=dataUri;image.alt=name||'image';
insertNode(image);afterChange();
},
insertTable:function(rows,columns){
rows=Math.max(1,Math.min(20,rows|0));
columns=Math.max(1,Math.min(20,columns|0));
editor.focus();
var table=document.createElement('table');table.setAttribute('border','1');
var body=document.createElement('tbody');
for(var r=0;r<rows;r++){
var row=document.createElement('tr');
for(var c=0;c<columns;c++)row.appendChild(makeCell(r===0?'th':'td'));
body.appendChild(row);
}
table.appendChild(body);insertNode(table);
var paragraph=document.createElement('p');paragraph.appendChild(document.createElement('br'));
if(table.nextSibling)table.parentNode.insertBefore(paragraph,table.nextSibling);
else table.parentNode.appendChild(paragraph);
afterChange();
},
editTable:function(action){
var range=currentRange();
var cell=range?closestElement(range.anchorNode,'td,th'):null;
if(!cell){try{RichEditorAndroid.onTableResult(false);}catch(e){}return false;}
var row=cell.parentElement;
var table=closestElement(cell,'table');
if(!table||!row){try{RichEditorAndroid.onTableResult(false);}catch(e){}return false;}
var index=cell.cellIndex;var i;
if(action==='addRow'){
var newRow=document.createElement('tr');
for(i=0;i<row.cells.length;i++)newRow.appendChild(makeCell('td'));
row.parentNode.insertBefore(newRow,row.nextSibling);
}else if(action==='removeRow'){
row.parentNode.removeChild(row);
if(table.rows.length===0)table.parentNode.removeChild(table);
}else if(action==='addColumn'){
for(i=0;i<table.rows.length;i++){
var targetRow=table.rows[i];
var reference=targetRow.cells[Math.min(index,targetRow.cells.length-1)];
var newCell=makeCell(reference?reference.tagName.toLowerCase():'td');
if(reference)targetRow.insertBefore(newCell,reference.nextSibling);
else targetRow.appendChild(newCell);
}
}else if(action==='removeColumn'){
for(i=0;i<table.rows.length;i++){
var target=table.rows[i].cells[index];if(target)target.parentNode.removeChild(target);
}
if(table.rows.length&&table.rows[0].cells.length===0)table.parentNode.removeChild(table);
}else if(action==='deleteTable'){
table.parentNode.removeChild(table);
}else{
try{RichEditorAndroid.onTableResult(false);}catch(e){}return false;
}
afterChange();
try{RichEditorAndroid.onTableResult(true);}catch(e){}
return true;
},
undo:function(){
record();
if(historyIndex<=0)return false;
historyIndex--;ignoreInput=true;editor.innerHTML=historyStack[historyIndex];ignoreInput=false;
resetFind();notifyState();return true;
},
redo:function(){
record();
if(historyIndex<0||historyIndex>=historyStack.length-1)return false;
historyIndex++;ignoreInput=true;editor.innerHTML=historyStack[historyIndex];ignoreInput=false;
resetFind();notifyState();return true;
},
findNext:function(query){return findNext(query);},
replace:function(query,replacement,all){
if(!query){try{RichEditorAndroid.onReplaceResult(0);}catch(e){}return 0;}
var replaced=0;
if(all){
if(query!==findQuery)resetFind();
findQuery=query;
var walker=document.createTreeWalker(editor,NodeFilter.SHOW_TEXT,null,false);
var node;var lowerQuery=query.toLowerCase();
while((node=walker.nextNode())){
var parent=node.parentElement;if(parent&&parent.closest('script,style'))continue;
var original=node.nodeValue||'';var lower=original.toLowerCase();
var from=0;var index;var result='';var last=0;
while((index=lower.indexOf(lowerQuery,from))>=0){
result+=original.substring(last,index)+replacement;
replaced++;last=index+query.length;from=last;
}
if(last>0){result+=original.substring(last);node.nodeValue=result;}
}
if(replaced)afterChange();
notifyFind(0,0);
}else{
if(query!==findQuery||!activeMatchIsValid())findNext(query);
if(activeMatchIsValid()){
var value=activeNode.nodeValue;
activeNode.nodeValue=value.substring(0,activeStart)+replacement+value.substring(activeEnd);
replaced=1;afterChange();findNext(query);
}
}
try{RichEditorAndroid.onReplaceResult(replaced);}catch(e){}
return replaced;
}
};
notifyState();
})();
</script>
</body></html>"""
