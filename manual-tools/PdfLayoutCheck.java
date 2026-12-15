import java.io.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.text.*;
public class PdfLayoutCheck extends PDFTextStripper {
  int page=0;
  PdfLayoutCheck() throws IOException { super(); }
  protected void startPage(PDPage p) throws IOException { page++; System.out.println("PAGE "+page); super.startPage(p); }
  protected void writeString(String text, java.util.List<TextPosition> positions) throws IOException {
    float min=10000,max=-10000;
    for(TextPosition p:positions) {min=Math.min(min,p.getYDirAdj());max=Math.max(max,p.getYDirAdj());}
    if(min<115 || max>790)System.out.println("Y="+min+".."+max+" "+text);
  }
  public static void main(String[] a)throws Exception{try(PDDocument d=PDDocument.load(new File(a[0]))){new PdfLayoutCheck().getText(d);}}
}
