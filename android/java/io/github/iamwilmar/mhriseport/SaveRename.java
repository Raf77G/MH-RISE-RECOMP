package io.github.iamwilmar.mhriseport;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// Renaming a hunter, a Palico or a Palamute in the port's own save (the Switch's files), without Android (SaveFiles does
// the files, the backup and the menu's side). Works on SaveData's tree, so a name of another length is fine: the values
// after it are laid out again by SaveData.write, and the deflated file, its sizes and its murmur3 are made again.
//
// Where a name lives:
//   data00-1.bin (the list of hunters the title screen shows): root 0x0b19f75b, the array 0x01b05969 has one class per
//     slot (the Nth entry belongs to the Nth hunter file: data001Slot.bin, data002Slot.bin, data003Slot.bin). Its field
//     0xf79f3af6 is the hunter's name; its array 0x696192ba has the buddies (0 Palico, 1 Palamute), a class 0x826c3831
//     each, with the name in 0xbcf6bc33.
//   the hunter's own file: the same name in many places (the guild card, the owner of every piece of gear that has one,
//     the buddies' list...), which have no common field. They're found by being exactly the old name instead.
// The field hashes were read from saves of both platforms. If a save doesn't have them in those places nothing is listed
// and nothing is changed.
final class SaveRename {
    private SaveRename() {}

    private static final int HUNTERS_ROOT = 0x0b19f75b, HUNTER_LIST = 0x01b05969, HUNTER_NAME = 0xf79f3af6;
    private static final int BUDDY_LIST = 0x696192ba, BUDDY = 0x826c3831, BUDDY_NAME = 0xbcf6bc33;

    // The longest name the menu lets through, in UTF-16 units. A little under what the game's own keyboard takes, to be on the
    // safe side: a name the game didn't expect is worse than one letter less.
    static final int MAX_HUNTER = 16, MAX_BUDDY = 12;

    static final class Target {
        final int slot;    // 0..2: which hunter file (SaveData.SLOTS)
        final int buddy;   // -1 the hunter; 0 the Palico, 1 the Palamute
        final String name;

        Target(int slot, int buddy, String name) {
            this.slot = slot;
            this.buddy = buddy;
            this.name = name;
        }

        int maxLength() {
            return buddy < 0 ? MAX_HUNTER : MAX_BUDDY;
        }
    }

    // ---- finding the names ------------------------------------------------------------------------------------------------

    private static SaveData.Field field(SaveData.Cls c, int hash) {
        for (SaveData.Field f : c.fields)
            if (f.hash == hash) return f;
        return null;
    }

    private static List<?> listOf(SaveData.Cls c, int hash) {
        SaveData.Field f = field(c, hash);
        if (f == null || !(f.value instanceof SaveData.Arr)) return null;
        SaveData.Arr a = (SaveData.Arr) f.value;
        return a.kind == 1 ? a.items : null;
    }

    private static SaveData.Cls hunter(List<SaveData.Root> system, int slot) {
        for (SaveData.Root r : system) {
            if (r.hash != HUNTERS_ROOT) continue;
            List<?> l = listOf(r.cls, HUNTER_LIST);
            return l != null && slot < l.size() ? (SaveData.Cls) l.get(slot) : null;
        }
        return null;
    }

    private static SaveData.Str str(SaveData.Cls c, int hash) {
        SaveData.Field f = field(c, hash);
        return f != null && f.value instanceof SaveData.Str ? (SaveData.Str) f.value : null;
    }

    private static SaveData.Str buddyName(SaveData.Cls hunter, int buddy) {
        List<?> l = listOf(hunter, BUDDY_LIST);
        if (l == null || buddy >= l.size()) return null;
        SaveData.Field b = field((SaveData.Cls) l.get(buddy), BUDDY);
        return b != null && b.value instanceof SaveData.Cls ? str((SaveData.Cls) b.value, BUDDY_NAME) : null;
    }

    private static String text(SaveData.Str s) {
        return s == null ? "" : new String(s.utf16, StandardCharsets.UTF_16LE);
    }

    private static SaveData.Str target(List<SaveData.Root> system, Target t) {
        SaveData.Cls h = hunter(system, t.slot);
        if (h == null) return null;
        return t.buddy < 0 ? str(h, HUNTER_NAME) : buddyName(h, t.buddy);
    }

    // Who the save has: the hunters of the files that exist (has[i]: SaveData.SLOTS[i] is there), each with its buddies
    static List<Target> targets(byte[] systemFile, boolean[] has) throws SaveData.Problem {
        SaveData.Opened o = open(SaveData.SYSTEM, systemFile);
        List<Target> out = new ArrayList<>();
        for (int slot = 0; slot < SaveData.SLOTS.length; slot++) {
            SaveData.Cls h = has[slot] ? hunter(o.roots, slot) : null;
            if (h == null) continue;
            String name = text(str(h, HUNTER_NAME));
            if (!name.isEmpty()) out.add(new Target(slot, -1, name));
            for (int b = 0; b < 2; b++) {
                name = text(buddyName(h, b));
                if (!name.isEmpty()) out.add(new Target(slot, b, name));
            }
        }
        return out;
    }

    // ---- changing them ----------------------------------------------------------------------------------------------------

    private static SaveData.Opened open(String name, byte[] file) throws SaveData.Problem {
        SaveData.Opened o = SaveData.open(name, file, new long[0], null, -1);
        // The port's save is the Switch's. A plain one (another release's) or Steam's has other layouts and is converted by
        // the import first, never edited here.
        if (o.steam || o.foreign || o.flags != SaveData.FLAG_DEFLATE)
            throw new SaveData.Problem(name + " isn't in the port's own save format; import it first");
        return o;
    }

    private static byte[] utf16(String s) {
        return s.getBytes(StandardCharsets.UTF_16LE);
    }

    // data00-1.bin with that one name changed
    static byte[] system(byte[] file, Target t, String to) throws SaveData.Problem {
        SaveData.Opened o = open(SaveData.SYSTEM, file);
        SaveData.Str s = target(o.roots, t);
        if (s == null || !text(s).equals(t.name)) throw new SaveData.Problem("the hunter list doesn't have " + t.name + " there");
        s.utf16 = utf16(to);
        byte[] out = SaveData.switchFile(SaveData.SYSTEM, SaveData.write(o.roots, o.base));
        // Read back, so a bad file never goes anywhere
        SaveData.Opened back = open(SaveData.SYSTEM, out);
        if (!text(target(back.roots, t)).equals(to)) throw new SaveData.Problem("the new hunter list doesn't read back");
        return out;
    }

    // A hunter's file with every string that is exactly the old name made the new one; count[0] is how many
    static byte[] slot(byte[] file, String name, String from, String to, int[] count) throws SaveData.Problem {
        SaveData.Opened o = open(name, file);
        byte[] a = utf16(from), b = utf16(to);
        int n = 0;
        for (SaveData.Root r : o.roots) n += replace(r.cls, a, b);
        count[0] = n;
        if (n == 0) throw new SaveData.Problem("this hunter's file doesn't have " + from + " in it");
        o.body = null;  // (the old data, not needed: write makes it again from the tree)
        byte[] out = SaveData.switchFile(name, SaveData.write(o.roots, o.base));
        o.roots = null;
        SaveData.Opened back = open(name, out);
        int left = 0;
        for (SaveData.Root r : back.roots) left += count(r.cls, a);
        if (left != 0) throw new SaveData.Problem("the new file still has the old name");
        return out;
    }

    private static int replace(SaveData.Cls c, byte[] from, byte[] to) {
        int n = 0;
        for (SaveData.Field f : c.fields) {
            Object v = f.value;
            if (v instanceof SaveData.Str) {
                SaveData.Str s = (SaveData.Str) v;
                if (Arrays.equals(s.utf16, from)) {
                    s.utf16 = to.clone();
                    n++;
                }
            } else if (v instanceof SaveData.Cls) {
                n += replace((SaveData.Cls) v, from, to);
            } else if (v instanceof SaveData.Arr) {
                SaveData.Arr arr = (SaveData.Arr) v;
                for (int i = 0; i < arr.items.size(); i++) {
                    Object e = arr.items.get(i);
                    if (e instanceof SaveData.Cls) n += replace((SaveData.Cls) e, from, to);
                    else if (arr.memberType == 0xf && e instanceof byte[] && Arrays.equals((byte[]) e, from)) {
                        arr.items.set(i, to.clone());
                        n++;
                    }
                }
            }
        }
        return n;
    }

    private static int count(SaveData.Cls c, byte[] s) {
        int n = 0;
        for (SaveData.Field f : c.fields) {
            Object v = f.value;
            if (v instanceof SaveData.Str) {
                if (Arrays.equals(((SaveData.Str) v).utf16, s)) n++;
            } else if (v instanceof SaveData.Cls) {
                n += count((SaveData.Cls) v, s);
            } else if (v instanceof SaveData.Arr) {
                SaveData.Arr arr = (SaveData.Arr) v;
                for (Object e : arr.items) {
                    if (e instanceof SaveData.Cls) n += count((SaveData.Cls) e, s);
                    else if (arr.memberType == 0xf && e instanceof byte[] && Arrays.equals((byte[]) e, s)) n++;
                }
            }
        }
        return n;
    }

    // What the menu accepts as a name: not empty, not too long, no control characters or line breaks
    static String check(Target t, String to) {
        if (to.isEmpty()) return "empty";
        if (to.length() > t.maxLength()) return "long";
        for (int i = 0; i < to.length(); i++)
            if (Character.isISOControl(to.charAt(i))) return "chars";
        return null;
    }
}
