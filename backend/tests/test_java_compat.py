import subprocess
import os
import base64
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

java_code = r"""
import java.security.*;
import java.security.spec.*;
import java.util.Base64;
import java.nio.charset.StandardCharsets;

public class TestSign {
    public static void main(String[] args) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();

        String pubPem = "-----BEGIN PUBLIC KEY-----\n" + 
            Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(kp.getPublic().getEncoded()) +
            "\n-----END PUBLIC KEY-----\n";

        String text = "attendance-v1\n1CE24IC002\n56821e93-1172-4e1d-9c6f-a08fa16a990d\nt9eeoa\n1795889618768\n";
        byte[] msgBytes = text.getBytes(StandardCharsets.UTF_8);

        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(msgBytes);
        byte[] derSig = sig.sign();
        String sigB64 = Base64.getEncoder().encodeToString(derSig);

        System.out.println("PUBKEY:" + Base64.getEncoder().encodeToString(pubPem.getBytes(StandardCharsets.UTF_8)));
        System.out.println("SIG:" + sigB64);
        System.out.println("MSG:" + Base64.getEncoder().encodeToString(msgBytes));
    }
}
"""

with open("TestSign.java", "w") as f:
    f.write(java_code)

jdk_bin = r"C:\Users\HP\.jdks\openjdk-21.0.2\bin"
javac = os.path.join(jdk_bin, "javac.exe") if os.path.exists(os.path.join(jdk_bin, "javac.exe")) else "javac"
java = os.path.join(jdk_bin, "java.exe") if os.path.exists(os.path.join(jdk_bin, "java.exe")) else "java"

res = subprocess.run([javac, "TestSign.java"], capture_output=True, text=True)
if res.returncode != 0:
    print("Javac error:", res.stderr)
else:
    run_res = subprocess.run([java, "TestSign"], capture_output=True, text=True)
    out = run_res.stdout
    if os.path.exists("TestSign.java"): os.remove("TestSign.java")
    if os.path.exists("TestSign.class"): os.remove("TestSign.class")
    
    lines = dict(line.split(":", 1) for line in out.strip().splitlines() if ":" in line)
    pub_pem = base64.b64decode(lines["PUBKEY"]).decode("utf-8")
    sig = base64.b64decode(lines["SIG"])
    msg = base64.b64decode(lines["MSG"])

    pub_key = serialization.load_pem_public_key(pub_pem.encode("utf-8"))
    try:
        pub_key.verify(sig, msg, ec.ECDSA(hashes.SHA256()))
        print("VERIFY_RESULT: SUCCESS")
    except Exception as e:
        print("VERIFY_RESULT: FAILED", e)
