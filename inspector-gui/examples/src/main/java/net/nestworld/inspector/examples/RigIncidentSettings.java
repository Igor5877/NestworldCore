package net.nestworld.inspector.examples;

import java.util.List;
import java.util.concurrent.TimeUnit;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;

/**
 * TEST TOOLING: incident settings through the public settings API of a real server (persistent scope).
 * usage: RigIncidentSettings &lt;port&gt; get | set &lt;session|persistent&gt; key value [key value ...] | reset &lt;scope&gt; key ...
 */
public final class RigIncidentSettings {
    public static void main(String[] a) throws Exception {
        Inspector in = Inspector.create(BridgeConnection.connect("127.0.0.1", Integer.parseInt(a[0])).provider(), Runnable::run);
        Thread.sleep(2500);
        Result<SettingsSnapshot> r = in.settings().list("inspector").get(15, TimeUnit.SECONDS);
        if (a[1].equals("get")) {
            if (r.value() == null) System.out.println("settings " + r.availability() + " " + r.error());
            else r.value().toString().replace("SettingInfo[", "\nSettingInfo[").lines().filter(l -> l.contains("key=inspector.incident")).forEach(System.out::println);
        } else {
            List<SettingChange> l = new java.util.ArrayList<>();
            boolean set = a[1].equals("set");
            long rev = r.value() == null ? -1 : r.value().revision();
            for (int i = 3; i < a.length; i += set ? 2 : 1) l.add(new SettingChange(a[i], set ? a[i + 1] : null, -1));
            var res = (set ? in.settings().apply(a[2], rev, l) : in.settings().reset(a[2], rev, l)).get(15, TimeUnit.SECONDS);
            System.out.println(a[1] + " " + a[2] + " " + res.availability() + " " + res.error() + " " + res.value());
        }
        System.exit(0);
    }
}
