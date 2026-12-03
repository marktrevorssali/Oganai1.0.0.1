package org.oganai.ui;
import org.oganai.core.*;
import static org.oganai.core.Model.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

// M1/M2 - Presentation layer. Owns one OganaiService and the seven-page Swing workspace.
// Private UI helpers hide layout and event wiring; filesystem rules remain in the core.
final class DesktopApp {
    // Single engine facade shared by every screen of this desktop session.
    private final OganaiService svc=new OganaiService(OganaiService.defaultData());

    // Window controls and available navigation destinations.
    private JFrame frame;
    private JPanel content, nav;
    private JLabel status;
    private final String[] pages= {
        "Overview", "Folders", "Duplicates", "Organize", "Quarantine", "Activity", "Settings"
    };

    // Interface state, including busy, preview and modal guards for scheduled maintenance.
    private int page=0;
    private boolean busy=false, dark, previewOpen;
    private int modalDepth=0;
    private Color bg, panel, fg, muted, line, accent, selection, navBg, navFg;
    private long lastAuto=System.currentTimeMillis();
    private javax.swing.Timer timer;
    private final List<JButton> navButtons=new ArrayList<>();

    // Read the saved appearance setting when constructing the window controller.
    DesktopApp()throws Exception {
        dark=svc.settings().dark();
    }

    // Centralize light and dark colours and Swing font defaults for a consistent interface.
    private void palette() {
        bg=dark?new Color(23, 28, 38):new Color(246, 248, 251);
        panel=dark?new Color(33, 40, 53):Color.WHITE;
        fg=dark?new Color(232, 238, 247):new Color(29, 42, 61);
        muted=dark?new Color(166, 181, 200):new Color(87, 104, 126);
        line=dark?new Color(62, 73, 90):new Color(220, 227, 235);
        accent=dark?new Color(111, 216, 191):new Color(0, 113, 96);
        selection=dark?new Color(40, 82, 78):new Color(216, 242, 235);
        navBg=new Color(23, 37, 54);
        navFg=new Color(196, 209, 226);
        for (Object key:Collections.list(UIManager.getDefaults().keys()))if (key.toString().endsWith(".font"))UIManager.put(key, new Font("Segoe UI", Font.PLAIN, 13));
        for (String key:new String[] {
            "Panel", "Button", "TextField", "TextArea", "CheckBox", "ComboBox", "Table", "OptionPane", "ScrollPane", "Viewport", "List", "Spinner", "Label"
        }) {
            UIManager.put(key+".background", panel);
            UIManager.put(key+".foreground", fg);
        }
        UIManager.put("Table.gridColor", line);
        UIManager.put("TableHeader.background", bg);
        UIManager.put("TableHeader.foreground", muted);
        UIManager.put("Table.selectionBackground", selection);
        UIManager.put("Table.selectionForeground", fg);
        UIManager.put("TextField.caretForeground", fg);
        UIManager.put("TextArea.caretForeground", fg);
        UIManager.put("TextField.selectionBackground", selection);
        UIManager.put("TextField.selectionForeground", fg);
        UIManager.put("List.selectionBackground", selection);
        UIManager.put("List.selectionForeground", fg);
    }

    // Create the main window, handle safe closure, and start the in-process maintenance timer.
    void show() {
        palette();
        frame=new JFrame("Oganai | File manager");
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.setMinimumSize(new Dimension(960, 640));
        frame.setSize(1180, 780);
        frame.setLocationRelativeTo(null);
        frame.addWindowListener(new WindowAdapter() {
            public void windowClosing(WindowEvent e) {
                if (busy) {
                    message("An operation is running. Close after it finishes.");
                    return;
                }
                timer.stop();
                try {
                    svc.close();
                } catch (Exception ex) {
                    message(ex.getMessage());
                }
                frame.dispose();
                System.exit(0);
            }
        });
        shell();
        frame.setVisible(true);
        timer=new javax.swing.Timer(30000, e->tick());
        timer.start();
        tick();
    }

    // Build the reusable navigation sidebar, status bar, content area and Ctrl+1 to Ctrl+7 shortcuts.
    private void shell() {
        JPanel root=new JPanel(new BorderLayout());
        root.setBackground(bg);
        nav=new JPanel();
        nav.setLayout(new BoxLayout(nav, BoxLayout.Y_AXIS));
        nav.setBackground(navBg);
        nav.setBorder(new EmptyBorder(28, 16, 20, 16));
        nav.setPreferredSize(new Dimension(205, 500));
        JLabel brand=new JLabel("oganai.");
        brand.setFont(new Font("Segoe UI", Font.BOLD, 32));
        brand.setForeground(Color.WHITE);
        brand.setAlignmentX(Component.LEFT_ALIGNMENT);
        nav.add(brand);
        JLabel sub=new JLabel("FILE WORKSPACE");
        sub.setForeground(new Color(151, 173, 194));
        sub.setFont(new Font("Segoe UI", Font.BOLD, 11));
        sub.setAlignmentX(Component.LEFT_ALIGNMENT);
        nav.add(sub);
        nav.add(Box.createVerticalStrut(34));
        navButtons.clear();
        for (int i=0; i<pages.length; i++) {
            final int n=i;
            JButton b=button(pages[i], ()->go(n));
            b.setHorizontalAlignment(SwingConstants.LEFT);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            b.setPreferredSize(new Dimension(173, 44));
            b.setToolTipText("Ctrl+"+(i+1));
            b.setBorder(new EmptyBorder(11, 15, 11, 12));
            nav.add(b);
            nav.add(Box.createVerticalStrut(5));
            navButtons.add(b);
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_1+i, InputEvent.CTRL_DOWN_MASK), "page"+i);
            root.getActionMap().put("page"+i, new AbstractAction() {
                public void actionPerformed(ActionEvent e) {
                    go(n);
                }
            });
        }
        nav.add(Box.createVerticalGlue());
        JLabel local=new JLabel("Local storage only");
        local.setForeground(new Color(151, 173, 194));
        local.setAlignmentX(Component.LEFT_ALIGNMENT);
        nav.add(local);
        nav.add(Box.createVerticalStrut(5));
        JLabel ver=new JLabel("Version 1.0.1");
        ver.setForeground(new Color(151, 173, 194));
        ver.setAlignmentX(Component.LEFT_ALIGNMENT);
        nav.add(ver);
        root.add(nav, BorderLayout.WEST);
        content=new JPanel(new BorderLayout(0, 18));
        content.setBackground(bg);
        content.setBorder(new EmptyBorder(28, 28, 22, 28));
        root.add(content);
        status=new JLabel("Ready | Files stay on this device");
        status.setBorder(new EmptyBorder(10, 20, 10, 20));
        status.setForeground(muted);
        status.setBackground(panel);
        status.setOpaque(true);
        root.add(status, BorderLayout.SOUTH);
        frame.setContentPane(root);
        go(page);
        frame.revalidate();
        frame.repaint();
    }

    // Reuse common button styling and delegate click behaviour to a supplied Runnable.
    // Busy-state checks prevent overlapping actions through these controls.
    private JButton button(String text, Runnable action) {
        JButton b=new JButton(text);
        b.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        b.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        b.setBackground(panel);
        b.setForeground(fg);
        b.setOpaque(true);
        b.setContentAreaFilled(true);
        b.setFocusPainted(true);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(line), new EmptyBorder(8, 13, 8, 13)));
        b.addActionListener(e-> {
            if (!busy)action.run();
        });
        return b;
    }

    // Reuse button() and apply the accent palette for primary actions.
    private JButton primary(String text, Runnable action) {
        JButton b=button(text, action);
        b.setBackground(dark?new Color(130, 223, 201):new Color(0, 105, 91));
        b.setForeground(dark?new Color(19, 45, 41):Color.WHITE);
        return b;
    }

    // Navigate to a selected page, updating sidebar highlighting and closing the preview state.
    private void go(int i) {
        if (busy)return;
        previewOpen=false;
        page=i;
        for (int j=0; j<navButtons.size(); j++) {
            navButtons.get(j).setBackground(j==i?new Color(41, 76, 89):navBg);
            navButtons.get(j).setForeground(j==i?Color.WHITE:navFg);
            navButtons.get(j).setFont(new Font("Segoe UI", j==i?Font.BOLD:Font.PLAIN, 14));
        }
        switch (i) {
            case 0->overview();
            case 1->folders();
            case 2->duplicates();
            case 3->organize();
            case 4->quarantine();
            case 5->activity();
            case 6->settings();
        }
    }

    // Build the shared page title, explanatory text and body container.
    private JPanel heading(String title, String desc) {
        content.removeAll();
        JPanel top=new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setOpaque(false);
        JLabel h=new JLabel(title);
        h.setFont(new Font("Segoe UI", Font.BOLD, 30));
        h.setForeground(fg);
        top.add(h);
        top.add(Box.createVerticalStrut(7));
        JLabel d=new JLabel(desc);
        d.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        d.setForeground(muted);
        top.add(d);
        content.add(top, BorderLayout.NORTH);
        JPanel body=new JPanel(new BorderLayout(0, 14));
        body.setOpaque(false);
        content.add(body);
        return body;
    }

    // Refresh Swing layout and repaint after changing page contents.
    private void done() {
        content.revalidate();
        content.repaint();
    }

    // Reusable horizontal control row for page toolbars.
    private JPanel bar(Component...c) {
        JPanel p=new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        p.setOpaque(false);
        for (Component x:c)p.add(x);
        return p;
    }

    // M3/M4 - Anonymous subclasses of DefaultTableModel and JTable override editing,
    // column typing and tooltip methods. Swing calls these overrides through base types.
    // Default selection is single-row; quarantine explicitly changes this to multiple selection.
    private JTable table(String[] cols, List<Object[]> rows) {
        DefaultTableModel m=new DefaultTableModel(cols, 0) {
            public boolean isCellEditable(int r, int c) {
                return false;
            }
            public Class<?> getColumnClass(int c) {
                return getRowCount()==0||getValueAt(0, c)==null?Object.class:getValueAt(0, c).getClass();
            }
        };
        rows.forEach(m::addRow);
        JTable t=new JTable(m) {
            public String getToolTipText(MouseEvent e) {
                int r=rowAtPoint(e.getPoint()), c=columnAtPoint(e.getPoint());
                return r<0||c<0?null:Objects.toString(getValueAt(r, c), "");
            }
        };
        styleTable(t);
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        t.setAutoCreateRowSorter(true);
        return t;
    }

    // Apply common table styling and use a specialized DefaultTableCellRenderer for cell padding.
    private void styleTable(JTable t) {
        t.setRowHeight(38);
        t.setSelectionBackground(selection);
        t.setSelectionForeground(fg);
        t.setBackground(panel);
        t.setForeground(fg);
        t.setGridColor(line);
        t.setShowVerticalLines(false);
        t.setShowHorizontalLines(true);
        t.setIntercellSpacing(new Dimension(0, 1));
        t.getTableHeader().setReorderingAllowed(false);
        t.getTableHeader().setPreferredSize(new Dimension(0, 36));
        t.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 12));
        t.setFillsViewportHeight(true);
        t.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        DefaultTableCellRenderer cell=new DefaultTableCellRenderer() {
            public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int col) {
                super.getTableCellRendererComponent(table, value, selected, focus, row, col);
                setBorder(new EmptyBorder(0, 9, 0, 9));
                return this;
            }
        };
        t.setDefaultRenderer(Object.class, cell);
    }

    // Wrap content in a scroll pane with consistent borders.
    private JScrollPane scroll(Component t) {
        JScrollPane s=new JScrollPane(t);
        s.setBorder(BorderFactory.createLineBorder(line));
        return s;
    }

    // Convert a sorted/filtered visual row index into its underlying model index.
    private int selected(JTable t) {
        return t.getSelectedRow()<0?-1:t.convertRowIndexToModel(t.getSelectedRow());
    }

    // Show a modal message and track modal depth to postpone automatic maintenance.
    private void message(String s) {
        modalDepth++;
        try {
            JOptionPane.showMessageDialog(frame, s, "Oganai", JOptionPane.INFORMATION_MESSAGE);
        } finally {
            modalDepth--;
        }
    }

    // Ask for explicit user confirmation before a potentially destructive action.
    private boolean confirm(String s) {
        modalDepth++;
        try {
            return JOptionPane.showConfirmDialog(frame, s, "Confirm", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)==JOptionPane.YES_OPTION;
        } finally {
            modalDepth--;
        }
    }

    // Queue progress updates on the Swing event-dispatch thread, where UI changes belong.
    private void progress(String s) {
        SwingUtilities.invokeLater(()->status.setText(s));
    }

    // M3/M4 - A SwingWorker subclass runs a supplied Callable off the UI thread and overrides
    // doInBackground() and done(). The typed Consumer handles the result on the UI thread.
    // This reuses one execution mechanism for many different operations.
    private <T> void work(String title, Callable<T> job, Consumer<T> after) {
        if (busy)return;
        busy=true;
        status.setText(title);
        frame.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        new SwingWorker<T, Void>() {
            protected T doInBackground()throws Exception {
                return job.call();
            }
            protected void done() {
                busy=false;
                frame.setCursor(Cursor.getDefaultCursor());
                try {
                    T value=get();
                    status.setText("Ready");
                    after.accept(value);
                } catch (Exception e) {
                    Throwable x=e.getCause()==null?e:e.getCause();
                    status.setText("Operation stopped — see message");
                    message(x.getMessage()==null?x.toString():x.getMessage());
                }
            }
        }.execute();
    }

    // Scan in the background and invoke the requested screen update when finished.
    private void scanThen(Runnable after) {
        work("Scanning folders…", ()->svc.scan(this::progress), s-> {
            status.setText(s.files().size()+" files • "+s.warnings().size()+" skipped");
            after.run();
        });
    }

    // Display the last scan/planning warnings for entries that could not be processed.
    private void warnings() {
        List<String>w=svc.latest().warnings();
        JTextArea t=new JTextArea(w.isEmpty()?"No warnings.":String.join("\n", w), 18, 85);
        t.setEditable(false);
        JOptionPane.showMessageDialog(frame, scroll(t), "Scan warnings", JOptionPane.INFORMATION_MESSAGE);
    }

    // Show folder, scanned-file and quarantine counts plus storage usage by category.
    private void overview() {
        JPanel body=heading("Overview", "A clearer view of the files you have chosen to manage.");
        Scan s=svc.latest();
        Map<String, Long> sizes=new TreeMap<>();
        for (var f:s.files())sizes.merge(category(f.path()), f.size(), Long::sum);
        JPanel metrics=new JPanel(new GridLayout(1, 3, 10, 0));
        metrics.setOpaque(false);
        for (String[] x:new String[][] {
            {
                "REGISTERED FOLDERS", ""+svc.roots().size()
            }, {
                "SCANNED FILES", ""+s.files().size()
            }, {
                "QUARANTINED", ""+svc.quarantine().size()
            }
        }) {
            JPanel p=new JPanel(new BorderLayout());
            p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(line), new EmptyBorder(16, 16, 16, 16)));
            JLabel l=new JLabel(x[0]);
            l.setForeground(muted);
            JLabel v=new JLabel(x[1]);
            v.setFont(new Font("SansSerif", Font.BOLD, 32));
            v.setForeground(accent);
            p.add(l, BorderLayout.NORTH);
            p.add(v);
            metrics.add(p);
        }
        JPanel center=new JPanel(new BorderLayout(0, 12));
        center.setOpaque(false);
        center.add(metrics, BorderLayout.NORTH);
        Usage usage=new Usage(sizes);
        usage.setPreferredSize(new Dimension(500, Math.max(330, 80+sizes.size()*30)));
        center.add(scroll(usage), BorderLayout.CENTER);
        body.add(center);
        body.add(bar(primary("Scan folders", ()->scanThen(this::overview)), button("View skipped files", this::warnings)), BorderLayout.NORTH);
        body.add(new JLabel("Total scanned size: "+bytes(s.files().stream().mapToLong(FileInfo::size).sum())+"   •   Data stored locally"), BorderLayout.SOUTH);
        done();
    }

    // M3 - Usage extends JPanel, reusing layout, borders and painting infrastructure while
    // specializing paintComponent(Graphics) to draw the storage chart. Calling super preserves
    //-INHERITANCE-- base painting behaviour. This is a UI hierarchy, not a file-domain action hierarchy.
    private final class Usage extends JPanel {
        final Map<String, Long> sizes;
        Usage(Map<String, Long>s) {
            sizes=s;
            setBackground(panel);
            setBorder(BorderFactory.createLineBorder(line));
        }
        //METHOD OVERRIDING
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D x=(Graphics2D)g.create();
            x.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            x.setColor(fg);
            x.setFont(new Font("SansSerif", Font.BOLD, 16));
            x.drawString("Storage by category", 20, 30);
            long total=sizes.values().stream().mapToLong(Long::longValue).sum();
            if (sizes.isEmpty()) {
                x.setColor(muted);
                x.setFont(new Font("SansSerif", Font.PLAIN, 14));
                x.drawString("Scan your folders to see file usage.", 20, 65);
            } else {
                int y=60;
                for (var e:sizes.entrySet()) {
                    x.setColor(muted);
                    x.setFont(new Font("SansSerif", Font.PLAIN, 12));
                    x.drawString(e.getKey(), 20, y+13);
                    int w=Math.max(0, getWidth()-230);
                    x.setColor(line);
                    x.fillRect(130, y, w, 15);
                    x.setColor(accent);
                    x.fillRect(130, y, total==0?0:(int)(w*(double)e.getValue()/total), 15);
                    x.setColor(fg);
                    x.drawString(bytes(e.getValue()), getWidth()-87, y+13);
                    y+=30;
                }
            }
            x.dispose();
        }
    }

    // Manage the list of registered paths. Unregistering a folder does not delete its files.
    private void folders() {
        JPanel b=heading("Folders", "Only registered folders are eligible for scanning and changes.");
        List<Path> list=new ArrayList<>(svc.roots());
        JTable t=table(new String[] {
            "Folder", "Scanned files"
        }, list.stream().map(p->new Object[] {
            p, svc.latest().files().stream().filter(f->f.path().startsWith(p)).count()
        }).toList());
        b.add(scroll(t));
        b.add(bar(primary("Add folder", ()-> {
            JFileChooser c=new JFileChooser();
            c.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (c.showOpenDialog(frame)==JFileChooser.APPROVE_OPTION)work("Adding folder…", ()-> {
                svc.addFolder(c.getSelectedFile().toPath());
                return true;
            }, v->folders());
        }), button("Remove selected", ()-> {
            int i=selected(t);
            if (i>=0&&confirm("Unregister this folder? No files will be removed."))work("Removing folder…", ()-> {
                svc.removeFolder(list.get(i));
                return true;
            }, v->folders());
        }), button("Scan", ()->scanThen(this::folders)), button("Skipped files", this::warnings)), BorderLayout.NORTH);
        done();
    }

    // Let the user select a default keeper policy and run read-only duplicate detection.
    private void duplicates() {
        JPanel b=heading("Duplicates", "Find identical content, choose a keeper and review all removals.");
        JComboBox<Keep> keep=new JComboBox<>(Keep.values());
        b.add(bar(new JLabel("Keep by default:"), keep, primary("Find duplicates", ()-> {
            Keep k=(Keep)keep.getSelectedItem();
            work("Scanning and hashing…", ()-> {
                svc.scan(this::progress);
                return svc.duplicates(this::progress);
            }, groups->duplicateResults(groups, k));
        })), BorderLayout.NORTH);
        b.add(new JLabel("Duplicate candidates are confirmed with full SHA-256 before a plan is shown.", SwingConstants.CENTER));
        done();
    }

    // Display duplicate groups and allow one retained copy per group before generating the plan.
    private void duplicateResults(List<DuplicateGroup> groups, Keep k) {
        JPanel b=heading("Duplicates — choose keepers", groups.size()+" duplicate groups found. Select a group to choose which copy stays.");
        Map<String, Path> chosen=new HashMap<>();
        for (var g:groups)chosen.put(g.hash(), OganaiService.keeper(g, k).path());
        DefaultTableModel m=new DefaultTableModel(new String[] {
            "Group", "Copies", "Each file", "Keep this file"
        }, 0) {
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        for (int i=0; i<groups.size(); i++) {
            var g=groups.get(i);
            m.addRow(new Object[] {
                i+1, g.files().size(), bytes(g.files().getFirst().size()), chosen.get(g.hash())
            });
        }
        JTable t=new JTable(m);
        styleTable(t);
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        b.add(scroll(t));
        b.add(bar(button("Choose keeper…", ()-> {
            int i=t.getSelectedRow();
            if (i<0)return;
            var g=groups.get(i);
            Object[] opts=g.files().stream().map(FileInfo::path).toArray();
            Object p=JOptionPane.showInputDialog(frame, "Which copy should stay?", "Choose keeper", JOptionPane.PLAIN_MESSAGE, null, opts, chosen.get(g.hash()));
            if (p!=null) {
                chosen.put(g.hash(), (Path)p);
                m.setValueAt(p, i, 3);
            }
        }), primary("Review plan", ()->work("Preparing preview…", ()->svc.duplicatePlan(groups, chosen, k), this::review)), button("Back", this::duplicates), button("Skipped files", this::warnings)), BorderLayout.NORTH);
        done();
    }

    // Collect the organization options and request a preview, not a direct filesystem change.
    private void organize() {
        JPanel b=heading("Organize", "Sort files into sensible categories. Nothing moves until you approve the plan.");
        JComboBox<Path> roots=new JComboBox<>(svc.roots().toArray(Path[]::new));
        JCheckBox recursive=new JCheckBox("Include subfolders"), empty=new JCheckBox("Quarantine empty files"), old=new JCheckBox("Quarantine installers older than");
        JSpinner days=new JSpinner(new SpinnerNumberModel(60, 1, 3650, 1));
        JPanel form=new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setBorder(new EmptyBorder(18, 15, 18, 15));
        form.add(bar(new JLabel("Folder"), roots));
        form.add(Box.createVerticalStrut(15));
        form.add(bar(recursive));
        form.add(bar(empty));
        form.add(bar(old, days, new JLabel("days")));
        form.add(Box.createVerticalStrut(20));
        form.add(bar(primary("Preview organization", ()-> {
            Path p=(Path)roots.getSelectedItem();
            if (p==null) {
                message("Register a folder first.");
                return;
            }
            boolean r=recursive.isSelected(), e=empty.isSelected();
            int d=old.isSelected()?(int)days.getValue():0;
            work("Scanning and planning…", ()-> {
                svc.scan(this::progress);
                return svc.organize(p, d, e, r, false, this::progress);
            }, this::review);
        })));
        b.add(form, BorderLayout.NORTH);
        done();
    }

    // Show an editable Boolean approval column in an otherwise read-only preview table.
    // Pass only checked indices to the service after confirmation.
    private void review(Plan plan) {
        previewOpen=true;
        JPanel b=heading("Review changes", plan.title()+"  •  "+plan.changes().size()+" proposed changes");
        JLabel banner=new JLabel("  PREVIEW ONLY — Nothing has changed. Untick anything you want to keep.");
        banner.setOpaque(true);
        banner.setBackground(dark?new Color(78, 61, 30):new Color(255, 238, 194));
        banner.setForeground(dark?new Color(255, 225, 158):new Color(100, 65, 0));
        banner.setBorder(new EmptyBorder(12, 8, 12, 8));
        DefaultTableModel m=new DefaultTableModel(new String[] {
            "Apply", "Action", "Source", "Destination", "Reason"
        }, 0) {
            public Class<?> getColumnClass(int c) {
                return c==0?Boolean.class:Object.class;
            }
            public boolean isCellEditable(int r, int c) {
                return c==0;
            }
        };
        for (var c:plan.changes())m.addRow(new Object[] {
            true, c.kind(), c.source().path(), c.destination()==null?"Quarantine":c.destination(), c.reason()
        });
        JTable t=new JTable(m);
        styleTable(t);
        t.getColumnModel().getColumn(0).setMaxWidth(65);
        t.getColumnModel().getColumn(1).setPreferredWidth(100);
        t.getColumnModel().getColumn(2).setPreferredWidth(300);
        t.getColumnModel().getColumn(3).setPreferredWidth(250);
        t.getColumnModel().getColumn(4).setPreferredWidth(220);
        b.add(banner, BorderLayout.NORTH);
        b.add(scroll(t));
        b.add(bar(button("Select all", ()-> {
            for (int i=0; i<m.getRowCount(); i++)m.setValueAt(true, i, 0);
        }), button("Select none", ()-> {
            for (int i=0; i<m.getRowCount(); i++)m.setValueAt(false, i, 0);
        }), primary("Apply selected", ()-> {
            if (t.isEditing())t.getCellEditor().stopCellEditing();
            List<Integer> selected=new ArrayList<>();
            for (int i=0; i<m.getRowCount(); i++)if (Boolean.TRUE.equals(m.getValueAt(i, 0)))selected.add(i);
            if (selected.isEmpty()) {
                message("No changes selected.");
                return;
            }
            if (confirm("Apply "+selected.size()+" reviewed changes?"))work("Applying plan…", ()->svc.apply(plan, selected, this::progress), this::result);
        }), button("Cancel", ()->go(page)), button("Skipped files", this::warnings)), BorderLayout.SOUTH);
        done();
    }

    // Display the result and allow reversal of the completed batch or navigation to Activity.
    private void result(Result r) {
        previewOpen=false;
        JPanel b=heading("Changes complete", r.succeeded()+" succeeded • "+r.failures().size()+" failed or skipped");
        JTextArea details=new JTextArea(r.failures().isEmpty()?"All selected changes completed. You can undo the batch from Activity.":String.join("\n", r.failures()));
        details.setEditable(false);
        b.add(scroll(details));
        b.add(bar(primary("Undo this batch", ()-> {
            if (confirm("Undo this batch?"))work("Undoing…", ()->svc.undo(r.batch(), this::progress), v-> {
                message(v.succeeded()+" restored.\n"+String.join("\n", v.failures()));
                go(5);
            });
        }), button("Activity", ()->go(5)), button("Back", ()->go(page))), BorderLayout.NORTH);
        done();
    }

    // Show currently quarantined entries. Support filtering, Ctrl+A, select all/clear, bulk restore
    // and single-file permanent erasure. Actions use history IDs, not displayed filenames.
    private void quarantine() {
        JPanel b=heading("Quarantine", "Review removed files and restore them safely to their original locations.");
        List<History> rows=svc.quarantine();
        DateTimeFormatter date=DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm");
        JTable t=table(new String[] {
            "File name", "Original location", "Size", "Removed on"
        }, rows.stream().map(h->new Object[] {
            h.source().getFileName().toString(), h.source().getParent().toString(), h.size(), Instant.ofEpochMilli(h.time()).atZone(ZoneId.systemDefault()).toLocalDateTime()
        }).toList());
        /* Unlike the default table mode, quarantine supports multiple non-adjacent rows. */
        t.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        t.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        int[] widths= {
            180, 380, 90, 170
        };
        for (int i=0; i<widths.length; i++) {
            t.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            t.getColumnModel().getColumn(i).setMinWidth(i==1?150:75);
        }
        t.getColumnModel().getColumn(2).setCellRenderer(new DefaultTableCellRenderer() {
            protected void setValue(Object v) {
                setText(v instanceof Number n?bytes(n.longValue()):"");
                setHorizontalAlignment(SwingConstants.RIGHT);
                setBorder(new EmptyBorder(0, 8, 0, 8));
            }
        });
        t.getColumnModel().getColumn(3).setCellRenderer(new DefaultTableCellRenderer() {
            protected void setValue(Object v) {
                setText(v instanceof LocalDateTime d?date.format(d):"");
                setBorder(new EmptyBorder(0, 8, 0, 8));
            }
        });
        @SuppressWarnings("unchecked") TableRowSorter<TableModel> sorter=(TableRowSorter<TableModel>)t.getRowSorter();
        JTextField search=new JTextField(23);
        search.setToolTipText("Search file name or original folder");
        search.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(line), new EmptyBorder(8, 10, 8, 10)));
        JLabel count=new JLabel();
        count.setForeground(muted);
        JButton all=button("Select all", ()->t.selectAll()), none=button("Clear selection", t::clearSelection);
        JButton restore=primary("Restore selected", ()-> {
            /* Capture the exact selected history records before showing confirmation. */
            List<History> chosen=selectedHistory(t, rows);
            if (chosen.isEmpty())return;
            if (!confirm("Restore "+chosen.size()+" selected file(s)?\nFiles will return to their original locations. Existing files will not be overwritten."))return;
            /* Pass stable IDs to the core; the engine checks each record and its file again. */
            List<String> ids=chosen.stream().map(History::id).toList();
            work("Restoring "+ids.size()+" files…", ()->svc.restoreSelected(ids, this::progress), r-> {
                quarantine();
                status.setText(r.succeeded()+" restored | "+r.failures().size()+" failed or skipped");
                showRestoreResult(ids.size(), r);
            });
        });
        JButton erase=button("Erase permanently…", ()-> {
            List<History> chosen=selectedHistory(t, rows);
            if (chosen.size()!=1)return;
            History h=chosen.getFirst();
            if (confirm("Permanently erase this one quarantined file? This CANNOT be undone.\n"+h.source()))work("Erasing…", ()-> {
                svc.erase(h.id(), true);
                return true;
            }, v-> {
                quarantine();
                status.setText("One file permanently erased");
            });
        });
        erase.setForeground(dark?new Color(255, 163, 163):new Color(170, 45, 45));
        erase.setToolTipText("Permanent erasure is limited to one selected file at a time.");
        /* Keep buttons and the selected/shown/total counts synchronized with the current selection. */
        Runnable update=()-> {
            int selected=t.getSelectedRowCount();
            count.setText(selected+" selected  /  "+t.getRowCount()+" shown  /  "+rows.size()+" total");
            restore.setEnabled(selected>0);
            restore.setText(selected>0?"Restore selected ("+selected+")":"Restore selected");
            erase.setEnabled(selected==1);
            all.setEnabled(t.getRowCount()>0&&selected<t.getRowCount());
            none.setEnabled(selected>0);
        };
        t.getSelectionModel().addListSelectionListener(e->update.run());
        search.getDocument().addDocumentListener(new DocumentListener() {
            private void filter() {
                /* Clear stale selections when the filter changes; quote user text to avoid regex interpretation. */
                t.clearSelection();
                String q=search.getText().trim();
                sorter.setRowFilter(q.isEmpty()?null:RowFilter.regexFilter("(?i)"+Pattern.quote(q), 0, 1));
                update.run();
            }
            public void insertUpdate(DocumentEvent e) {
                filter();
            }
            public void removeUpdate(DocumentEvent e) {
                filter();
            }
            public void changedUpdate(DocumentEvent e) {
                filter();
            }
        });
        t.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_A, InputEvent.CTRL_DOWN_MASK), "selectVisible");
        t.getActionMap().put("selectVisible", new AbstractAction() {
            public void actionPerformed(ActionEvent e) {
                if (!busy)t.selectAll();
            }
        });
        JPanel controls=new JPanel(new BorderLayout(0, 10));
        controls.setOpaque(false);
        JLabel summary=new JLabel(rows.size()+" quarantined files  |  "+bytes(rows.stream().mapToLong(History::size).sum())+" stored");
        summary.setFont(new Font("Segoe UI", Font.BOLD, 14));
        summary.setForeground(fg);
        controls.add(summary, BorderLayout.NORTH);
        JPanel searchRow=new JPanel(new BorderLayout(10, 0));
        searchRow.setOpaque(false);
        searchRow.add(bar(new JLabel("Search"), search), BorderLayout.WEST);
        JPanel countBox=new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 8));
        countBox.setOpaque(false);
        countBox.add(count);
        searchRow.add(countBox, BorderLayout.CENTER);
        controls.add(searchRow);
        b.add(controls, BorderLayout.NORTH);
        if (rows.isEmpty()) {
            JPanel empty=new JPanel(new GridBagLayout());
            empty.setBackground(panel);
            empty.setBorder(BorderFactory.createLineBorder(line));
            JLabel msg=new JLabel("Quarantine is empty. Removed files will appear here.");
            msg.setForeground(muted);
            empty.add(msg);
            b.add(empty);
        } else b.add(scroll(t));
        JPanel footer=new JPanel(new BorderLayout(0, 8));
        footer.setOpaque(false);
        footer.add(bar(all, none, restore, erase), BorderLayout.NORTH);
        JLabel hint=new JLabel("<html>Ctrl+A selects all shown files. Clear search to select every file.<br>Permanent erasure cannot be undone.</html>");
        hint.setForeground(muted);
        footer.add(hint, BorderLayout.SOUTH);
        b.add(footer, BorderLayout.SOUTH);
        update.run();
        done();
    }

    // M5 - Convert selected view indices to model indices after sorting/filtering.
    // This preserves the correct action identity even when displayed rows are reordered.
    static List<History> selectedHistory(JTable t, List<History> rows) {
        return Arrays.stream(t.getSelectedRows()).map(t::convertRowIndexToModel).mapToObj(rows::get).toList();
    }

    // Present success counts and detailed errors; avoid hiding partial restoration failures.
    private void showRestoreResult(int requested, Result r) {
        String summary=r.succeeded()+" of "+requested+" files restored.";
        if (r.failures().isEmpty()) {
            message(summary);
            return;
        }
        JTextArea detail=new JTextArea(String.join("\n\n", r.failures()), 12, 64);
        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        detail.setCaretPosition(0);
        JPanel p=new JPanel(new BorderLayout(0, 10));
        p.add(new JLabel(summary+" Some files could not be restored."), BorderLayout.NORTH);
        p.add(scroll(detail));
        modalDepth++;
        try {
            JOptionPane.showMessageDialog(frame, p, "Restore results", JOptionPane.WARNING_MESSAGE);
        } finally {
            modalDepth--;
        }
    }

    // Group history by batch, show details, and offer undo of remaining eligible actions.
    private void activity() {
        JPanel b=heading("Activity", "Every file action is journaled. Select a batch to undo its remaining changes.");
        List<History> rows=svc.history();
        Map<String, List<History>> groups=new LinkedHashMap<>();
        for (var h:rows)groups.computeIfAbsent(h.batch(), k->new ArrayList<>()).add(h);
        List<String> ids=new ArrayList<>(groups.keySet());
        JTable t=table(new String[] {
            "Date", "Actions", "Available to undo", "Batch"
        }, ids.stream().map(id-> {
            var r=groups.get(id);
            return new Object[] {
                Instant.ofEpochMilli(r.getFirst().time()).atZone(ZoneId.systemDefault()).toLocalDateTime(), r.size(), r.stream().filter(h->h.status().equals("DONE")).count(), id
            };
        }).toList());
        b.add(scroll(t));
        b.add(bar(primary("Undo selected batch", ()-> {
            int i=selected(t);
            if (i>=0&&confirm("Undo all remaining changes in this batch?"))work("Undoing…", ()->svc.undo(ids.get(i), this::progress), r-> {
                message(r.succeeded()+" restored.\n"+String.join("\n", r.failures()));
                activity();
            });
        }), button("View details", ()-> {
            int i=selected(t);
            if (i<0)return;
            JTextArea a=new JTextArea(String.join("\n\n", groups.get(ids.get(i)).stream().map(h->h.status()+" | "+h.kind()+"\n"+h.source()+" -> "+h.destination()+"\n"+h.message()).toList()), 18, 88);
            a.setEditable(false);
            JOptionPane.showMessageDialog(frame, scroll(a), "Batch details", JOptionPane.INFORMATION_MESSAGE);
        }), button("Open logs", ()-> {
            try {
                Desktop.getDesktop().open(svc.data().resolve("logs").toFile());
            } catch (Exception e) {
                message(e.getMessage());
            }
        })), BorderLayout.NORTH);
        done();
    }

    // Collect validated numeric and path settings; request separate consent for automatic
    // erasure or category moves before saving the configuration.
    private void settings() {
        JPanel b=heading("Settings", "Control appearance, protected folders, retention and automatic organization.");
        Settings s=svc.settings();
        JCheckBox theme=new JCheckBox("Dark theme", s.dark()), autoErase=new JCheckBox("Allow automatic permanent erasure after retention", s.autoErase()), auto=new JCheckBox("Enable automatic tidying (category moves only)", s.automatic());
        JSpinner days=new JSpinner(new SpinnerNumberModel(s.retentionDays(), 1, 3650, 1)), interval=new JSpinner(new SpinnerNumberModel(s.intervalMinutes(), 1, 10080, 1));
        JTextArea protectedPaths=new JTextArea(String.join("\n", s.protectedFolders().stream().map(Path::toString).toList()), 5, 55);
        JPanel p=new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(16, 15, 16, 15));
        p.add(bar(theme));
        p.add(bar(new JLabel("Quarantine retention (days):"), days, autoErase));
        p.add(Box.createVerticalStrut(12));
        p.add(bar(new JLabel("Protected folders — one absolute path per line")));
        p.add(scroll(protectedPaths));
        p.add(Box.createVerticalStrut(12));
        p.add(bar(auto, new JLabel("Every"), interval, new JLabel("minutes")));
        p.add(bar(new JLabel("Folders eligible for automatic tidying:")));
        List<JCheckBox> checks=new ArrayList<>();
        List<Path> roots=new ArrayList<>(svc.roots());
        for (Path r:roots) {
            JCheckBox c=new JCheckBox(r.toString(), s.autoFolders().contains(r));
            checks.add(c);
            p.add(bar(c));
        }
        p.add(bar(new JLabel("Automation only runs while Oganai is open.")));
        p.add(bar(primary("Save settings", ()-> {
            if (autoErase.isSelected()&&!s.autoErase()&&!confirm("Allow permanent erasure of expired quarantined files without further prompts?"))return;
            if (auto.isSelected()&&!s.automatic()&&!confirm("Allow automatic category moves in the selected folders without individual previews?"))return;
            Set<Path> prot=new LinkedHashSet<>(), enabled=new LinkedHashSet<>();
            try {
                for (String l:protectedPaths.getText().split("\\R"))if (!l.isBlank()) {
                    Path path=Path.of(l.trim());
                    if (!path.isAbsolute())throw new IllegalArgumentException("Protected paths must be absolute");
                    prot.add(path.normalize());
                }
                for (int i=0; i<checks.size(); i++)if (checks.get(i).isSelected())enabled.add(roots.get(i));
                Settings next=new Settings(theme.isSelected(), (int)days.getValue(), autoErase.isSelected(), auto.isSelected(), (int)interval.getValue(), enabled, prot);
                work("Saving settings…", ()-> {
                    svc.saveSettings(next);
                    return next;
                }, v-> {
                    dark=v.dark();
                    palette();
                    shell();
                    status.setText("Settings saved");
                });
            } catch (Exception e) {
                message(e.getMessage());
            }
        })));
        b.add(scroll(p));
        done();
    }

    // Run enabled maintenance only when the app is idle and no review or modal dialog is open.
    // The settings interval gates execution; there is no separate background service.
    private void tick() {
        if (busy||previewOpen||modalDepth>0||Arrays.stream(Window.getWindows()).anyMatch(w->w instanceof Dialog d&&d.isModal()&&d.isShowing())||MenuSelectionManager.defaultManager().getSelectedPath().length>0)return;
        Settings s=svc.settings();
        long now=System.currentTimeMillis();
        if (now-lastAuto>=s.intervalMinutes()*60000L) {
            lastAuto=now;
            if (s.automatic()||s.autoErase())work("Running enabled maintenance…", ()-> {
                var errs=svc.retention();
                var rs=svc.automate(this::progress);
                return errs.size()+" retention errors; "+rs.stream().mapToInt(Result::succeeded).sum()+" automatic moves";
            }, r-> {
                status.setText(r);
                if (page==0||page==4||page==5)go(page);
            });
        }
    }
}
