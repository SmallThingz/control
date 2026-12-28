package app.smallthingz.mcp.provider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** A recorded approval for one installation in the requested provider service's settings. */
public final class McpApproval {
    /** Pass this opaque key back with the same service to revoke the installation. */
    public final String installationKey;
    public final int uid;
    public final String packageName;
    public final long firstInstallTime;
    public final List<String> signerSha256;
    public final long approvedRevision;
    /** Tool names recorded at approval, independent of the currently registered catalog. */
    public final List<String> scopeNames;
    /** Opaque resource IDs selected at approval, independent of current availability. */
    public final List<String> resourceNames;

    McpApproval(String installationKey, long approvedRevision, List<String> scopeNames) {
        // Existing ledger rows encode the installation identity using McpCaller.key().
        String[] parts = installationKey.split(":", -1);
        if (parts.length != 4 || parts[1].isEmpty()) throw new IllegalStateException("Invalid stored caller");
        try {
            uid = Integer.parseInt(parts[0]);
            firstInstallTime = Long.parseLong(parts[2]);
        } catch (NumberFormatException invalid) {
            throw new IllegalStateException("Invalid stored caller", invalid);
        }
        if (uid < 0 || firstInstallTime <= 0) throw new IllegalStateException("Invalid stored caller");
        List<String> signers = Arrays.asList(parts[3].split(",", -1));
        for (String signer : signers) {
            if (!signer.matches("[0-9a-f]{64}")) throw new IllegalStateException("Invalid stored signing certificate");
        }
        this.installationKey = installationKey;
        packageName = parts[1];
        signerSha256 = Collections.unmodifiableList(signers);
        this.approvedRevision = approvedRevision;
        List<String> names = new ArrayList<>(), resources = new ArrayList<>();
        for (String name : scopeNames) {
            if (McpResourceScope.isResource(name)) resources.add(name.substring(McpResourceScope.PREFIX.length()));
            else names.add(name);
        }
        Collections.sort(names);
        Collections.sort(resources);
        this.scopeNames = Collections.unmodifiableList(names);
        this.resourceNames = Collections.unmodifiableList(resources);
    }
}
