package com.asterion.nexus;

import java.io.IOException;
import java.util.List;

/** Ordinary spreadsheet display contract shared by XLSX, CSV and ODS.
 * A renderer sees one bounded occupied grid window; source readers own
 * package verification, temporary storage and their exact cell locations. */
interface NexusSpreadsheetReading extends java.io.Closeable {
    record SheetTab(int firstPage,String name){}
    List<SheetTab> sheetTabs() throws IOException;
    int count();
    String label(int index);
    String html(int index) throws IOException;
    android.graphics.Bitmap firstPreview() throws IOException;
}

final class NexusSpreadsheetGrid {
    record Page(int sheet,String name,long firstRow,long firstCol,long lastRow,long lastCol){}
    record Cell(long row,long col,String text,String formula){}
    interface Source {List<Cell> read(Page page) throws IOException;}
    private NexusSpreadsheetGrid(){}
    static String column(long n){StringBuilder s=new StringBuilder();while(n>0){n--;s.append((char)('A'+n%26));n/=26;}return s.reverse().toString();}
    static String label(Page p){return p.name+" · "+column(p.firstCol)+p.firstRow+":"+column(p.lastCol)+p.lastRow;}
    private static String escape(String text){return text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
    static String html(Page p,Source source)throws IOException{return html(p,source,null);}
    static String html(Page p,Source source,NexusSpreadsheetTextIndex.Cell selected)throws IOException{
        StringBuilder h=new StringBuilder("<html><meta name='viewport' content='width=device-width, initial-scale=1'><style>body{background:#0e1013;color:#f3f5f6;font:14px sans-serif;margin:12px 8px 80px}table{border-collapse:collapse}th,td{border-bottom:1px solid #24282e;padding:10px 7px;min-width:76px;max-width:320px;white-space:pre-wrap;overflow-wrap:anywhere;vertical-align:top}th{color:#bdc8d0;min-width:34px;font-weight:400}small{display:block;color:#bdc8d0;margin-top:3px}summary{cursor:pointer;list-style:none;overflow:hidden;text-overflow:ellipsis;max-height:3em}summary::-webkit-details-marker{display:none}details[open] summary{border-bottom:1px solid #c2dfef}details section{position:fixed;bottom:0;left:0;right:0;background:#0e1013;color:#f3f5f6;padding:14px 18px;max-height:40vh;overflow:auto;z-index:5;white-space:pre-wrap;overflow-wrap:anywhere}nav{display:flex;gap:26px;white-space:nowrap;overflow-x:auto;padding:12px 8px;position:sticky;top:0;background:#0e1013;color:#bdc8d0}nav a{color:inherit;text-decoration:none}nav a[aria-current=true]{color:#c2dfef;border-bottom:1px solid #c2dfef}</style><table><tr><th></th>");
        for(long col=p.firstCol;col<=p.lastCol;col++){h.append("<th>").append(column(col)).append("</th>");if(col==p.lastCol)break;}h.append("</tr>");
        List<Cell> cells=source.read(p);
        int at=0;
        for(long row=p.firstRow;row<=p.lastRow;row++){
            NexusSpreadsheetStream.active();h.append("<tr><th>").append(row).append("</th>");
            for(long col=p.firstCol;col<=p.lastCol;col++){
                boolean focus=selected!=null&&p.sheet==selected.sheet()&&row==selected.row()&&col==selected.column();
                h.append(focus?"<td style='border-bottom:1px solid #c2dfef'>":"<td>");
                if(at<cells.size()){
                    Cell cell=cells.get(at);
                    if(cell.row==row&&cell.col==col){
                        String value=escape(cell.text);
                        h.append("<details name='sheet-cells'><summary>").append(value.isEmpty()?"&nbsp;":value)
                            .append("</summary><section><small>").append(column(col)).append(row).append("</small>").append(value);
                        if(!cell.formula.isEmpty())h.append("<small>Formula: ").append(escape(cell.formula)).append("</small>");
                        h.append("</section></details>");
                        at++;
                    }
                }
                h.append("</td>");if(col==p.lastCol)break;
            }
            h.append("</tr>");if(row==p.lastRow)break;
        }
        if(at!=cells.size())throw new IOException("Spreadsheet page coverage differs");
        return h.append("</table></html>").toString();
    }
    /** Raster of the actual top-left visible portion of the first ordinary
     * reading page. Fixed viewport dimensions do not restrict source rows,
     * columns, cells or projection size. No formula execution or new value. */
    static android.graphics.Bitmap firstPreview(Page p,Source source)throws IOException{return firstPreview(p,source,false);}
    static android.graphics.Bitmap firstPreview(Page p,Source source,boolean verifiedEmpty)throws IOException{
        final int width=720,height=960,margin=28,top=88,rowHeight=43,colWidth=150,rowHead=58;
        final int rows=(height-top-margin)/rowHeight-1,cols=(width-margin*2-rowHead)/colWidth;
        long lastRow=p.firstRow+Math.min(p.lastRow-p.firstRow,rows-1L),lastCol=p.firstCol+Math.min(p.lastCol-p.firstCol,cols-1L);
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(width,height,android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas=new android.graphics.Canvas(bitmap);canvas.drawColor(android.graphics.Color.rgb(249,249,245));
        android.text.TextPaint ink=new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        ink.setTextSize(20);ink.setColor(android.graphics.Color.rgb(38,45,54));
        android.graphics.Paint grid=new android.graphics.Paint();grid.setColor(android.graphics.Color.rgb(177,185,194));
        canvas.drawText("SPREADSHEET · STORED CELLS",margin,36,ink);
        canvas.drawText(android.text.TextUtils.ellipsize(p.name,ink,width-2*margin,android.text.TextUtils.TruncateAt.END).toString(),margin,64,ink);
        int right=margin+rowHead+(int)(lastCol-p.firstCol+1)*colWidth,bottom=top+(int)(lastRow-p.firstRow+2)*rowHeight;
        for(int y=top;y<=bottom;y+=rowHeight)canvas.drawLine(margin,y,right,y,grid);
        canvas.drawLine(margin,top,margin,bottom,grid);
        for(int x=margin+rowHead;x<=right;x+=colWidth)canvas.drawLine(x,top,x,bottom,grid);
        for(long col=p.firstCol;col<=lastCol;col++){canvas.drawText(column(col),margin+rowHead+(col-p.firstCol)*colWidth+6,top+29,ink);if(col==lastCol)break;}
        for(long row=p.firstRow;row<=lastRow;row++){canvas.drawText(android.text.TextUtils.ellipsize(Long.toString(row),ink,rowHead-9,android.text.TextUtils.TruncateAt.END).toString(),margin+4,top+(row-p.firstRow+1)*rowHeight+29,ink);if(row==lastRow)break;}
        boolean actual=false;
        try{
            for(Cell cell:source.read(new Page(p.sheet,p.name,p.firstRow,p.firstCol,lastRow,lastCol))){
                NexusSpreadsheetStream.active();String value=cell.text,formula=cell.formula;
                if(value.isEmpty()&&!formula.isEmpty())value=formula;
                if(value.isBlank())continue;actual=true;
                String visible=value.replace('\n',' ').replace('\r',' ');
                visible=android.text.TextUtils.ellipsize(visible,ink,colWidth-12,android.text.TextUtils.TruncateAt.END).toString();
                float x=margin+rowHead+(cell.col-p.firstCol)*colWidth+6,y=top+(cell.row-p.firstRow+1)*rowHeight+29;
                canvas.drawText(visible,x,y,ink);
            }
        }catch(Exception e){bitmap.recycle();throw e;}
        // An independently parsed, genuinely empty workbook still has an
        // actual empty sheet grid. A failed or missed nonempty viewport is
        // not equivalent to that verified empty source.
        if(!actual&&!verifiedEmpty){bitmap.recycle();return null;}return bitmap;
    }
}
