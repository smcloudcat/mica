package com.mica.browser.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;

/** Static policy contract only: not an Android backup/restore or OEM D2D test. */
public class BackupPolicyTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final Set<String> DOMAINS = new HashSet<>(Arrays.asList(
            "root", "file", "database", "sharedpref", "external", "device_root",
            "device_file", "device_database", "device_sharedpref"));

    @Test
    public void manifestDisablesBackupAndWiresBothPlatformFormats() throws Exception {
        Element app = (Element) parse("AndroidManifest.xml")
                .getElementsByTagName("application").item(0);
        assertEquals("false", app.getAttributeNS(ANDROID, "allowBackup"));
        assertEquals("@xml/backup_rules", app.getAttributeNS(ANDROID, "fullBackupContent"));
        assertEquals("@xml/data_extraction_rules", app.getAttributeNS(ANDROID, "dataExtractionRules"));
        assertFalse("A custom agent needs a separate security review",
                app.hasAttributeNS(ANDROID, "backupAgent"));
    }

    @Test
    public void api29And30ExcludeEveryBackupDomain() throws Exception {
        Element rules = parse("res/xml/backup_rules.xml").getDocumentElement();
        assertEquals("full-backup-content", rules.getTagName());
        assertDenyAll(rules);
    }

    @Test
    public void api31AndLaterExcludeCloudAndDeviceTransferSeparately() throws Exception {
        Element rules = parse("res/xml/data_extraction_rules.xml").getDocumentElement();
        assertEquals("data-extraction-rules", rules.getTagName());
        NodeList cloud = rules.getElementsByTagName("cloud-backup");
        NodeList device = rules.getElementsByTagName("device-transfer");
        assertEquals(1, cloud.getLength());
        assertEquals(1, device.getLength());
        assertEquals(2, elementChildren(rules));
        Element cloudRules = (Element) cloud.item(0);
        assertEquals("true", cloudRules.getAttribute("disableIfNoEncryptionCapabilities"));
        assertDenyAll(cloudRules);
        assertDenyAll((Element) device.item(0));
    }

    /**
     * No includes: prefs contain extdl_token/plugin values, files contain proxy
     * configs/plugins, databases contain history/sessions, root includes WebView.
     * Cover device-protected and external storage too, including future files.
     * Empty XML is not an empty allowlist: Android would back up by default.
     */
    private static void assertDenyAll(Element rules) {
        assertEquals(0, rules.getElementsByTagName("include").getLength());
        Set<String> excluded = new HashSet<>();
        NodeList children = rules.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element)) continue;
            Element rule = (Element) node;
            assertEquals("exclude", rule.getTagName());
            assertEquals(".", rule.getAttribute("path"));
            assertTrue("Duplicate exclusion", excluded.add(rule.getAttribute("domain")));
        }
        assertEquals(DOMAINS, excluded);
        assertEquals(DOMAINS.size(), elementChildren(rules));
    }

    private static int elementChildren(Element parent) {
        int count = 0;
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element) count++;
        }
        return count;
    }

    private static Document parse(String relative) throws Exception {
        File file = new File("src/main", relative);
        assertTrue("Missing policy file: " + file, file.isFile());
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(file);
    }
}
