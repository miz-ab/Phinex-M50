import java.io.*;
import java.nio.file.*;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.rendering.PDFRenderer;
import javax.imageio.ImageIO;

public class PdfRead {
  public static void main(String[] args) throws Exception {
    try (PDDocument doc = PDDocument.load(new File(args[0]))) {
      if (args.length > 2 && args[2].equals("render")) {
        PDFRenderer renderer = new PDFRenderer(doc);
        for (int i=3;i<args.length;i++) {
          int page = Integer.parseInt(args[i]);
          ImageIO.write(renderer.renderImageWithDPI(page-1, 110), "png", new File(args[1]+"-"+page+".png"));
        }
      } else {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);
        try (PrintWriter out = new PrintWriter(args[1], "UTF-8")) {
          for (int page=1;page<=doc.getNumberOfPages();page++) {
            stripper.setStartPage(page); stripper.setEndPage(page);
            out.println("\n========== PDF PAGE "+page+" ==========\n");
            out.println(stripper.getText(doc));
          }
        }
        System.out.println("Pages: "+doc.getNumberOfPages()+"; extracted to "+args[1]);
      }
    }
  }
}
