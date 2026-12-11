package com.mica.browser.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.test.InstrumentationTestCase;

import org.xmlpull.v1.XmlPullParser;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Inspects installed package metadata and compiled policy XML only. Does not
 * start backup/restore, bmgr, network I/O, or read any user data. These checks
 * cannot establish whether an OEM's device-transfer implementation obeys policy.
 */
@SuppressWarnings("deprecation")
public final class BackupPolicyDeviceTest extends InstrumentationTestCase {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final Set<String> DOMAINS = new HashSet<>(Arrays.asList(
            "root", "file", "database", "sharedpref", "external", "device_root",
            "device_file", "device_database", "device_sharedpref"));

    public void testInstalledPackageDoesNotAllowBackup() throws Exception {
        Context target = getInstrumentation().getTargetContext();
        ApplicationInfo info = target.getPackageManager()
                .getApplicationInfo(target.getPackageName(), 0);
        assertEquals("Installed target must disable automatic backup", 0,
                info.flags & ApplicationInfo.FLAG_ALLOW_BACKUP);
    }

    public void testInstalledManifestReferencesBothCompiledPolicies() throws Exception {
        Context target = getInstrumentation().getTargetContext();
        ApplicationInfo info = target.getPackageManager()
                .getApplicationInfo(target.getPackageName(), 0);
        // Instrumentation can merge target/test assets. Keep the manifest and
        // resource resolution in the same installed-package AssetManager.
        Resources resources = target.getPackageManager().getResourcesForApplication(info);
        int legacy = 0;
        int modern = 0;
        boolean foundApplication = false;
        // Read the installed target APK's binary manifest, not source-tree XML
        // or a guessed resource name. No app-private user files are accessed.
        try (XmlResourceParser manifest = resources.getAssets()
                .openXmlResourceParser("AndroidManifest.xml")) {
            int event;
            while ((event = manifest.next()) != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && "manifest".equals(manifest.getName())) {
                    assertEquals("Must inspect the installed target manifest", info.packageName,
                            manifest.getAttributeValue(null, "package"));
                }
                if (event != XmlPullParser.START_TAG
                        || !"application".equals(manifest.getName())) continue;
                assertFalse("Multiple application elements", foundApplication);
                foundApplication = true;
                legacy = manifest.getAttributeResourceValue(ANDROID, "fullBackupContent", 0);
                modern = manifest.getAttributeResourceValue(ANDROID, "dataExtractionRules", 0);
            }
        }
        assertTrue("Missing installed application manifest element", foundApplication);
        assertTrue("Missing fullBackupContent XML reference", legacy != 0);
        assertTrue("Missing dataExtractionRules XML reference", modern != 0);
        assertFalse("Policies require different XML formats", legacy == modern);
        // Instrumentation on some ROMs remaps the manifest reference's package
        // byte (for example 0x7f -> 0x0a) independently of Resources lookup IDs.
        // Resolve installed-package names, but require identical type/entry bits
        // so a wrong manifest reference cannot silently select a guessed XML.
        int resolvedLegacy = resources.getIdentifier("backup_rules", "xml", info.packageName);
        int resolvedModern = resources.getIdentifier("data_extraction_rules", "xml", info.packageName);
        assertTrue("Missing installed backup_rules resource", resolvedLegacy != 0);
        assertTrue("Missing installed data_extraction_rules resource", resolvedModern != 0);
        assertEquals("Legacy manifest type/entry must match installed XML",
                legacy & 0x00ffffff, resolvedLegacy & 0x00ffffff);
        assertEquals("Modern manifest type/entry must match installed XML",
                modern & 0x00ffffff, resolvedModern & 0x00ffffff);
        assertEquals("xml", resources.getResourceTypeName(resolvedLegacy));
        assertEquals("xml", resources.getResourceTypeName(resolvedModern));
        assertLegacy(resources, resolvedLegacy);
        // Compiled XML can be inspected even on API 29-30, where the OS does
        // not consume dataExtractionRules. API 31+ actually uses that format.
        assertModern(resources, resolvedModern);
    }

    private void assertLegacy(Resources resources, int id) throws Exception {
        try (XmlResourceParser xml = resources.getXml(id)) {
            nextStart(xml);
            assertEquals("full-backup-content", xml.getName());
            assertDenyAllSection(xml);
            assertEquals(XmlPullParser.END_DOCUMENT, xml.next());
        }
    }

    private void assertModern(Resources resources, int id) throws Exception {
        try (XmlResourceParser xml = resources.getXml(id)) {
            nextStart(xml);
            assertEquals("data-extraction-rules", xml.getName());
            int depth = xml.getDepth();
            Set<String> transports = new HashSet<>();
            int event;
            while ((event = xml.next()) != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.END_TAG && xml.getDepth() == depth) break;
                if (event != XmlPullParser.START_TAG) continue;
                String name = xml.getName();
                assertTrue("Unexpected transport: " + name,
                        "cloud-backup".equals(name) || "device-transfer".equals(name));
                assertTrue("Duplicate transport: " + name, transports.add(name));
                if ("cloud-backup".equals(name)) {
                    assertTrue("Cloud encryption capability gate missing",
                            xml.getAttributeBooleanValue(null,
                                    "disableIfNoEncryptionCapabilities", false));
                }
                assertDenyAllSection(xml);
            }
            assertEquals(new HashSet<>(Arrays.asList("cloud-backup", "device-transfer")),
                    transports);
            assertEquals(XmlPullParser.END_TAG, event);
            assertEquals(XmlPullParser.END_DOCUMENT, xml.next());
        }
    }

    /** Called on a section START_TAG; leaves the parser on its END_TAG. */
    private void assertDenyAllSection(XmlResourceParser xml) throws Exception {
        int depth = xml.getDepth();
        Set<String> excluded = new HashSet<>();
        int event;
        while ((event = xml.next()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && xml.getDepth() == depth) break;
            if (event != XmlPullParser.START_TAG) continue;
            assertEquals("Only direct exclusions are permitted", depth + 1, xml.getDepth());
            assertEquals("No includes or default-inclusion sections", "exclude", xml.getName());
            assertEquals(".", xml.getAttributeValue(null, "path"));
            String domain = xml.getAttributeValue(null, "domain");
            assertTrue("Duplicate exclusion: " + domain, excluded.add(domain));
        }
        assertEquals(XmlPullParser.END_TAG, event);
        assertEquals("Every credential/device-protected domain must be excluded", DOMAINS, excluded);
    }

    private void nextStart(XmlResourceParser xml) throws Exception {
        int event;
        do { event = xml.next(); }
        while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT);
        assertEquals(XmlPullParser.START_TAG, event);
    }
}
