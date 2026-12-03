package org.oganai.ui;
import org.oganai.core.*;
import static org.oganai.core.Model.*;
import java.nio.file.*;
import java.util.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import javax.swing.*;
import java.lang.reflect.*;

// M5 - Desktop integration check. Exercises real Swing controls on a temporary test library
// and verifies restoration on disk. Reflection accesses the frame for testing only.
public class GuiCheck {
    // Fail immediately when a GUI assertion does not hold.
    static void check(boolean b, String m) {
        if (!b)throw new AssertionError(m);
    }

    // Recursively locate a matching component using its type and a predicate.
    static <T extends Component> T find(Container c, Class<T> type, java.util.function.Predicate<T> pred) {
        for (Component x:c.getComponents()) {
            if (type.isInstance(x)&&pred.test(type.cast(x)))return type.cast(x);
            if (x instanceof Container n) {
                T v=find(n, type, pred);
                if (v!=null)return v;
            }
        }
        return null;
    }

    // Find a required button by label or fail with a diagnostic.
    static JButton button(Container c, String text) {
        JButton b=find(c, JButton.class, x->x.getText()!=null&&x.getText().startsWith(text));
        if (b==null)throw new AssertionError("Button missing: "+text);
        return b;
    }

    // Paint the actual test window into a PNG for optional visual inspection.
    static void capture(JFrame f, String path)throws Exception {
        BufferedImage im=new BufferedImage(f.getWidth(), f.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g=im.createGraphics();
        f.paintAll(g);
        g.dispose();
        ImageIO.write(im, "png", Path.of(path).toFile());
    }

    // Require isolated storage, seed four quarantined test files, and exercise selection, search,
    // sorting, confirmation and bulk restoration on the Swing event-dispatch thread.
    public static void main(String[] args)throws Exception {
        if (System.getenv("LOCALAPPDATA")!=null&&!System.getenv("LOCALAPPDATA").isBlank())throw new IllegalStateException("Run with LOCALAPPDATA unset in an isolated test environment.");
        Path base=Files.createTempDirectory("oganai-gui-");
        System.setProperty("user.home", base.toString());
        Path root=Files.createDirectory(base.resolve("Test Documents"));
        try(var s=new OganaiService(OganaiService.defaultData())) {
            s.addFolder(root);
            for (String n:new String[] {
                "budget.xlsx", "meeting-notes.docx", "photo.png", "report.pdf"
            })Files.writeString(root.resolve(n), "");
            s.scan(x-> {
            });
            Plan p=s.organize(root, 0, true, false, false, x-> {
            });
            check(s.apply(p, java.util.stream.IntStream.range(0, p.changes().size()).boxed().toList(), x-> {
            }).succeeded()==4, "seed");
        }
        SwingUtilities.invokeAndWait(()-> {
            try {
                DesktopApp app=new DesktopApp();
                app.show();
                Field ff=DesktopApp.class.getDeclaredField("frame");
                ff.setAccessible(true);
                JFrame f=(JFrame)ff.get(app);
                capture(f, base.resolve("overview.png").toString());
                button(f, "Quarantine").doClick();
                JTable t=find(f, JTable.class, x->true);
                check(t.getRowCount()==4, "four files");
                button(f, "Select all").doClick();
                check(t.getSelectedRowCount()==4, "select all");
                check(!button(f, "Erase permanently").isEnabled(), "bulk erase blocked");
                capture(f, base.resolve("quarantine.png").toString());
                button(f, "Clear selection").doClick();
                check(t.getSelectedRowCount()==0, "clear selection");
                JTextField search=find(f, JTextField.class, x->true);
                search.setText("report");
                check(t.getRowCount()==1, "filter");
                button(f, "Select all").doClick();
                check(t.getSelectedRowCount()==1, "visible selection");
                search.setText("");
                check(t.getSelectedRowCount()==0, "filter clears selection");
                t.getRowSorter().toggleSortOrder(0);
                t.getRowSorter().toggleSortOrder(0);
                t.setRowSelectionInterval(0, 0);
                check(t.getValueAt(0, 0).equals("report.pdf"), "sort order");

                // Choose all and confirm the real UI action; automatically dismiss confirmation and completion dialogs.
                button(f, "Select all").doClick();
                javax.swing.Timer timer=new javax.swing.Timer(100, e-> {
                    for (Window w:Window.getWindows())if (w instanceof JDialog d&&d.isShowing()) {
                        JOptionPane p=find(d, JOptionPane.class, x->true);
                        if (p!=null)p.setValue(p.getOptionType()==JOptionPane.YES_NO_OPTION?JOptionPane.YES_OPTION:JOptionPane.OK_OPTION);
                    }
                });
                timer.start();
                button(f, "Restore selected").doClick();
                javax.swing.Timer verify=new javax.swing.Timer(200, e-> {
                    if (Files.exists(root.resolve("budget.xlsx"))&&Files.exists(root.resolve("report.pdf"))&&Files.exists(root.resolve("photo.png"))&&Files.exists(root.resolve("meeting-notes.docx"))&&find(f, JTable.class, x->true)==null) {
                        System.out.println("PASS UI: selection, search, sorting, bulk restore confirmation, restored files, empty state");
                        System.exit(0);
                    }
                });
                verify.start();
            } catch (Exception ex) {
                ex.printStackTrace();
                System.exit(1);
            }
        });
    }
}
