// X1 kill switch: Windows Filtering Platform filters that let traffic leave
// only through the VPN (the TUN's own addresses), plus xray.exe itself (to any
// address, through any adapter: it reaches the server, the Iranian sites that
// go direct and the resolvers for both), loopback, DHCP/IPv6 neighbor
// discovery and (optionally) the local network. Everything else, IPv4 and
// IPv6, in both directions and on every adapter, is blocked: during a
// reconnect or a switch, after Xray dies, after sleep or a network change.
// Nothing in here depends on which adapter is the way out (0.1.2).
//
// Loaded by guard.ps1 with Add-Type (Windows PowerShell 5.1, so C# 5 only).
//
// 0.1.2: the filters are static WFP objects (not in a dynamic session), with
// fixed keys: they stay when X1 or this helper dies, so a crash never opens
// the internet, and they are gone after a reboot (Windows only keeps objects
// marked persistent, which these are not), so they can never lock the
// computer for good. X1 removes them when the user turns the VPN off
// ("OFF"), and on start it finds ones a crash left ("STATE") and offers to
// reconnect or open the internet. Struct layouts are written by hand for x64,
// the same as Xray-core's proxy/tun/tun_windows_wfp.go.
using System;
using System.Collections.Generic;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;

namespace X1
{
    public sealed class Guard : IDisposable
    {
        [DllImport("fwpuclnt.dll")] static extern uint FwpmEngineOpen0(IntPtr serverName, uint authnService, IntPtr authIdentity, IntPtr session, out IntPtr engine);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmEngineClose0(IntPtr engine);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmTransactionBegin0(IntPtr engine, uint flags);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmTransactionCommit0(IntPtr engine);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmTransactionAbort0(IntPtr engine);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmSubLayerAdd0(IntPtr engine, IntPtr subLayer, IntPtr sd);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmFilterAdd0(IntPtr engine, IntPtr filter, IntPtr sd, out ulong id);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmFilterDeleteByKey0(IntPtr engine, ref Guid key);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmFilterGetByKey0(IntPtr engine, ref Guid key, out IntPtr filter);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmSubLayerDeleteByKey0(IntPtr engine, ref Guid key);
        [DllImport("fwpuclnt.dll")] static extern uint FwpmSubLayerGetByKey0(IntPtr engine, ref Guid key, out IntPtr subLayer);
        [DllImport("fwpuclnt.dll", CharSet = CharSet.Unicode)] static extern uint FwpmGetAppIdFromFileName0(string fileName, out IntPtr appId);
        [DllImport("fwpuclnt.dll")] static extern void FwpmFreeMemory0(ref IntPtr p);

        const uint RPC_C_AUTHN_WINNT = 10;
        const uint FWP_E_FILTER_NOT_FOUND = 0x80320003, FWP_E_SUBLAYER_NOT_FOUND = 0x80320007, FWP_E_ALREADY_EXISTS = 0x80320009;
        const uint FILTER_FLAG_CLEAR_ACTION_RIGHT = 8;
        const uint FWP_UINT8 = 1, FWP_UINT16 = 2, FWP_UINT32 = 3, FWP_BYTE_BLOB_TYPE = 12, FWP_V4_ADDR_MASK = 0x100, FWP_V6_ADDR_MASK = 0x101;
        const uint MATCH_EQUAL = 0, MATCH_FLAGS_ALL_SET = 6;
        const uint FLAG_IS_LOOPBACK = 1;
        const uint ACTION_BLOCK = 0x1001, ACTION_PERMIT = 0x1002;
        const uint IPPROTO_UDP = 17, IPPROTO_ICMPV6 = 58;

        static readonly Guid LAYER_CONNECT_V4 = new Guid("c38d57d1-05a7-4c33-904f-7fbceee60e82");
        static readonly Guid LAYER_CONNECT_V6 = new Guid("4a72393b-319f-44bc-84c3-ba54dcb3b6b4");
        static readonly Guid LAYER_RECV_V4 = new Guid("e1cd9fe7-f4b5-4273-96c0-592e487b8650");
        static readonly Guid LAYER_RECV_V6 = new Guid("a3b42c97-9f04-4672-b87e-cee9c483257f");

        static readonly Guid COND_FLAGS = new Guid("632ce23b-5167-435c-86d7-e903684aa80c");
        static readonly Guid COND_LOCAL_ADDRESS = new Guid("d9ee00de-c1ef-4617-bfe3-ffd8f5a08957");
        static readonly Guid COND_REMOTE_ADDRESS = new Guid("b235ae9a-1d64-49b8-a44c-5ff3d9095045");
        static readonly Guid COND_LOCAL_PORT = new Guid("0c1ba1af-5765-453f-af22-a8f7915ac77b");
        static readonly Guid COND_REMOTE_PORT = new Guid("c35a604d-d22b-4e1a-91b4-68f6744ee67b");
        static readonly Guid COND_PROTOCOL = new Guid("3971ef2b-623e-4f9a-8cb1-6e79b806b9a7");
        static readonly Guid COND_APP_ID = new Guid("d78e1e87-8644-4ea5-9437-d809ecefc971");

        // The heaviest matching filter of the sublayer decides.
        const byte W_BLOCK_ALL = 0, W_LAN = 1, W_BLOCK_NAMES = 2, W_PERMIT = 3, W_XRAY = 4;

        // fixed keys: a later X1 (after a crash) finds and removes what an earlier one left
        static readonly Guid SUBLAYER = new Guid("58314b53-0000-4c12-8a31-5831204b5300");
        const int SLOTS = 256;
        /// <summary>Filter key of slot [i] in bank [bank] (0 or 1): replacing goes to the other bank, in one transaction.</summary>
        static Guid Key(int bank, int i) { return new Guid(0x58314b46 + bank, (short)i, 0x4c12, 0x8a, 0x31, 0x58, 0x31, 0x20, 0x4b, 0x46, 0x00); }

        IntPtr engine = IntPtr.Zero;
        int bank = -1; // the bank in use, -1 none
        int count = 0;
        readonly List<IntPtr> mem = new List<IntPtr>();

        public Guard()
        {
            if (IntPtr.Size != 8) throw new Exception("64-bit Windows only");
            IntPtr session = Alloc(72);
            Marshal.WriteIntPtr(session, 16, Str("X1 kill switch"));
            // not dynamic: what is added outlives this session (until it is deleted or Windows restarts)
            IntPtr e;
            Check(FwpmEngineOpen0(IntPtr.Zero, RPC_C_AUTHN_WINNT, IntPtr.Zero, session, out e), "FwpmEngineOpen0");
            engine = e;
            FreeAll();
            bank = BankInUse();
            count = bank < 0 ? 0 : Count(bank);
        }

        bool Exists(Guid k)
        {
            IntPtr f;
            if (FwpmFilterGetByKey0(engine, ref k, out f) != 0) return false;
            FwpmFreeMemory0(ref f);
            return true;
        }

        int BankInUse()
        {
            for (int b = 0; b < 2; b++) if (Exists(Key(b, 0))) return b;
            return -1;
        }

        int Count(int b) { int n = 0; while (n < SLOTS && Exists(Key(b, n))) n++; return n; }

        bool SublayerExists()
        {
            Guid k = SUBLAYER;
            IntPtr p;
            if (FwpmSubLayerGetByKey0(engine, ref k, out p) != 0) return false;
            FwpmFreeMemory0(ref p);
            return true;
        }

        void AddSublayer()
        {
            IntPtr sl = Alloc(72);
            WriteGuid(sl, 0, SUBLAYER);
            Marshal.WriteIntPtr(sl, 16, Str("X1 kill switch"));
            Marshal.WriteInt16(sl, 64, unchecked((short)0xfffe));
            uint r = FwpmSubLayerAdd0(engine, sl, IntPtr.Zero);
            if (r != 0 && r != FWP_E_ALREADY_EXISTS) Check(r, "FwpmSubLayerAdd0");
        }

        /// <summary>The keys of every filter of both banks that exists (whatever an earlier run left), looked up before a transaction.</summary>
        List<Guid> ExistingKeys()
        {
            List<Guid> keys = new List<Guid>();
            for (int b = 0; b < 2; b++)
                for (int i = 0; i < SLOTS; i++)
                {
                    Guid k = Key(b, i);
                    if (!Exists(k)) break; // a bank is always filled from slot 0 on, in one transaction
                    keys.Add(k);
                }
            return keys;
        }

        /// <summary>
        /// One line from X1: "SET|exe=C:\..\xray.exe|tun4=172.19.0.0/30|tun6=fdfe::/126|lan=1", "OFF" or
        /// "STATE". Answers "OK n" (n filters in place now) or throws.
        /// </summary>
        public string Command(string line)
        {
            string[] parts = line.Split('|');
            if (parts[0] == "STATE") { bank = BankInUse(); count = bank < 0 ? 0 : Count(bank); return "OK " + count; }
            if (parts[0] == "OFF") { Replace(null); return "OK 0"; }
            if (parts[0] != "SET") throw new Exception("unknown command");
            Dictionary<string, string> kv = new Dictionary<string, string>();
            for (int i = 1; i < parts.Length; i++)
            {
                int eq = parts[i].IndexOf('=');
                if (eq > 0) kv[parts[i].Substring(0, eq)] = parts[i].Substring(eq + 1);
            }
            Replace(kv);
            return "OK " + count;
        }

        /// <summary>The old filters go and the new ones come in one transaction: no moment without a rule.</summary>
        void Replace(Dictionary<string, string> kv)
        {
            int next = BankInUse() == 0 ? 1 : 0;
            // looked up first: inside the transaction only calls that succeed (no "not found" in the middle of it)
            List<Guid> old = ExistingKeys();
            bool hasSublayer = SublayerExists();
            Check(FwpmTransactionBegin0(engine, 0), "FwpmTransactionBegin0");
            List<ulong> added = new List<ulong>();
            try
            {
                foreach (Guid k in old) { Guid key = k; Check(FwpmFilterDeleteByKey0(engine, ref key), "FwpmFilterDeleteByKey0"); }
                if (kv != null) { if (!hasSublayer) AddSublayer(); AddAll(kv, added, next); }
                else if (hasSublayer)
                {
                    Guid s = SUBLAYER;
                    Check(FwpmSubLayerDeleteByKey0(engine, ref s), "FwpmSubLayerDeleteByKey0");
                }
                Check(FwpmTransactionCommit0(engine), "FwpmTransactionCommit0");
            }
            catch
            {
                FwpmTransactionAbort0(engine);
                FreeAll();
                throw;
            }
            FreeAll();
            bank = kv == null ? -1 : next;
            count = added.Count;
        }

        int slot;
        int slotBank;

        void AddAll(Dictionary<string, string> kv, List<ulong> added, int toBank)
        {
            slot = 0; slotBank = toBank;
            string exe = Get(kv, "exe");
            bool lan = Get(kv, "lan") == "1";
            IntPtr appId = IntPtr.Zero;
            if (exe.Length > 0) Check(FwpmGetAppIdFromFileName0(exe, out appId), "FwpmGetAppIdFromFileName0 " + exe);
            try
            {
                for (int l = 0; l < 4; l++)
                {
                    bool v6l = l >= 2, connect = l % 2 == 0;
                    Guid layer = l == 0 ? LAYER_CONNECT_V4 : l == 1 ? LAYER_RECV_V4 : l == 2 ? LAYER_CONNECT_V6 : LAYER_RECV_V6;

                    // xray.exe (by its full path): a hard permit out to anywhere, through any adapter (other sublayers'
                    // blocks, Windows Firewall among them, do not override it), so it reaches the server, the direct
                    // sites and the resolvers whichever adapter is the way out. Replies to it come in.
                    if (appId != IntPtr.Zero)
                        added.Add(Add(layer, "permit xray.exe", connect ? FILTER_FLAG_CLEAR_ACTION_RIGHT : 0, ACTION_PERMIT, W_XRAY,
                            L(Cond(COND_APP_ID, MATCH_EQUAL, FWP_BYTE_BLOB_TYPE, appId))));

                    // loopback
                    added.Add(Add(layer, "permit loopback", 0, ACTION_PERMIT, W_PERMIT, L(Cond(COND_FLAGS, MATCH_FLAGS_ALL_SET, FWP_UINT32, (IntPtr)FLAG_IS_LOOPBACK))));
                    // the TUN: connections whose local address is the TUN's own
                    string tun = Get(kv, v6l ? "tun6" : "tun4");
                    if (tun.Length > 0)
                    {
                        string[] p = tun.Split('/');
                        added.Add(Add(layer, "permit the VPN adapter", 0, ACTION_PERMIT, W_PERMIT, L(Prefix(COND_LOCAL_ADDRESS, IPAddress.Parse(p[0]), int.Parse(p[1])))));
                    }
                    if (!v6l)
                    {
                        // DHCP keeps the real adapter's address, which Xray's own connections use
                        added.Add(Add(layer, "permit DHCP", 0, ACTION_PERMIT, W_PERMIT, L(
                            Cond(COND_PROTOCOL, MATCH_EQUAL, FWP_UINT8, (IntPtr)IPPROTO_UDP),
                            Cond(COND_LOCAL_PORT, MATCH_EQUAL, FWP_UINT16, (IntPtr)68),
                            Cond(COND_REMOTE_PORT, MATCH_EQUAL, FWP_UINT16, (IntPtr)67))));
                    }
                    else
                    {
                        // neighbor / multicast listener discovery (ICMPv6 type and code sit in the port fields), DHCPv6
                        List<IntPtr> nd = new List<IntPtr>();
                        nd.Add(Cond(COND_PROTOCOL, MATCH_EQUAL, FWP_UINT8, (IntPtr)IPPROTO_ICMPV6));
                        foreach (int t in new int[] { 130, 131, 132, 133, 134, 135, 136, 137, 143 }) nd.Add(Cond(COND_LOCAL_PORT, MATCH_EQUAL, FWP_UINT16, (IntPtr)t));
                        nd.Add(Cond(COND_REMOTE_PORT, MATCH_EQUAL, FWP_UINT16, (IntPtr)0));
                        added.Add(Add(layer, "permit IPv6 neighbor discovery", 0, ACTION_PERMIT, W_PERMIT, nd));
                        added.Add(Add(layer, "permit DHCPv6", 0, ACTION_PERMIT, W_PERMIT, L(
                            Cond(COND_PROTOCOL, MATCH_EQUAL, FWP_UINT8, (IntPtr)IPPROTO_UDP),
                            Cond(COND_LOCAL_PORT, MATCH_EQUAL, FWP_UINT16, (IntPtr)546),
                            Cond(COND_REMOTE_PORT, MATCH_EQUAL, FWP_UINT16, (IntPtr)547))));
                    }

                    // DNS, DNS over TLS/QUIC, LLMNR and NetBIOS names never leave outside the VPN, not even to the
                    // router: heavier than the local-network permit below
                    List<IntPtr> names = new List<IntPtr>();
                    Guid portField = connect ? COND_REMOTE_PORT : COND_LOCAL_PORT;
                    foreach (int port in connect ? new int[] { 53, 853, 5355, 137, 138 } : new int[] { 5355, 137, 138 })
                        names.Add(Cond(portField, MATCH_EQUAL, FWP_UINT16, (IntPtr)port));
                    added.Add(Add(layer, "block DNS/LLMNR/NetBIOS outside the VPN", 0, ACTION_BLOCK, W_BLOCK_NAMES, names));

                    if (lan)
                    {
                        List<IntPtr> c = new List<IntPtr>();
                        string[] nets = v6l ? new string[] { "fc00::/7", "fe80::/10", "ff00::/8" }
                            : new string[] { "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255/32" };
                        foreach (string n in nets) { string[] p = n.Split('/'); c.Add(Prefix(COND_REMOTE_ADDRESS, IPAddress.Parse(p[0]), int.Parse(p[1]))); }
                        added.Add(Add(layer, "permit the local network", 0, ACTION_PERMIT, W_LAN, c));
                    }
                    added.Add(Add(layer, "block everything else", 0, ACTION_BLOCK, W_BLOCK_ALL, new List<IntPtr>()));
                }
            }
            finally
            {
                if (appId != IntPtr.Zero) FwpmFreeMemory0(ref appId);
            }
        }

        static string Get(Dictionary<string, string> kv, string k) { string v; return kv.TryGetValue(k, out v) ? v : ""; }
        static List<IntPtr> L(params IntPtr[] a) { return new List<IntPtr>(a); }

        // ------------------------------------------------------------ structs (x64)

        // FWPM_FILTER_CONDITION0: GUID fieldKey (0), UINT32 matchType (16), FWP_CONDITION_VALUE0 {UINT32 type (24); union (32)} = 40
        IntPtr Cond(Guid field, uint match, uint type, IntPtr value)
        {
            IntPtr c = Alloc(40);
            WriteGuid(c, 0, field);
            Marshal.WriteInt32(c, 16, (int)match);
            Marshal.WriteInt32(c, 24, (int)type);
            Marshal.WriteIntPtr(c, 32, value);
            return c;
        }

        /// <summary>FWP_V4_ADDR_AND_MASK (host byte order) or FWP_V6_ADDR_AND_MASK.</summary>
        IntPtr Prefix(Guid field, IPAddress a, int bits)
        {
            byte[] b = a.GetAddressBytes();
            if (b.Length == 4)
            {
                IntPtr v = Alloc(8);
                uint addr = ((uint)b[0] << 24) | ((uint)b[1] << 16) | ((uint)b[2] << 8) | b[3];
                uint mask = bits == 0 ? 0u : uint.MaxValue << (32 - bits);
                Marshal.WriteInt32(v, 0, unchecked((int)(addr & mask)));
                Marshal.WriteInt32(v, 4, unchecked((int)mask));
                return Cond(field, MATCH_EQUAL, FWP_V4_ADDR_MASK, v);
            }
            IntPtr w = Alloc(24);
            Marshal.Copy(b, 0, w, 16);
            Marshal.WriteByte(w, 16, (byte)bits);
            return Cond(field, MATCH_EQUAL, FWP_V6_ADDR_MASK, w);
        }

        // FWPM_FILTER0, 200 bytes: filterKey 0, displayData 16, flags 32, providerKey 40, providerData 48,
        // layerKey 64, subLayerKey 80, weight 96 {type; union 104}, numFilterConditions 112, filterCondition 120,
        // action 128 {type; GUID 132}, providerContextKey 152, reserved 168, filterId 176, effectiveWeight 184
        ulong Add(Guid layer, string name, uint flags, uint action, byte weight, List<IntPtr> conds)
        {
            if (slot >= SLOTS) throw new Exception("too many filters");
            IntPtr f = Alloc(200);
            WriteGuid(f, 0, Key(slotBank, slot++));
            Marshal.WriteIntPtr(f, 16, Str("X1 kill switch: " + name));
            Marshal.WriteInt32(f, 32, (int)flags);
            WriteGuid(f, 64, layer);
            WriteGuid(f, 80, SUBLAYER);
            Marshal.WriteInt32(f, 96, (int)FWP_UINT8);
            Marshal.WriteInt64(f, 104, weight);
            Marshal.WriteInt32(f, 112, conds.Count);
            if (conds.Count > 0)
            {
                IntPtr arr = Alloc(40 * conds.Count);
                byte[] tmp = new byte[40];
                for (int i = 0; i < conds.Count; i++)
                {
                    Marshal.Copy(conds[i], tmp, 0, 40);
                    Marshal.Copy(tmp, 0, new IntPtr(arr.ToInt64() + 40L * i), 40);
                }
                Marshal.WriteIntPtr(f, 120, arr);
            }
            Marshal.WriteInt32(f, 128, (int)action);
            ulong id;
            Check(FwpmFilterAdd0(engine, f, IntPtr.Zero, out id), "FwpmFilterAdd0 (" + name + ")");
            return id;
        }

        static void WriteGuid(IntPtr p, int off, Guid g) { Marshal.Copy(g.ToByteArray(), 0, new IntPtr(p.ToInt64() + off), 16); }

        IntPtr Alloc(int n)
        {
            IntPtr p = Marshal.AllocHGlobal(n);
            byte[] z = new byte[n];
            Marshal.Copy(z, 0, p, n);
            mem.Add(p);
            return p;
        }

        IntPtr Str(string s) { IntPtr p = Marshal.StringToHGlobalUni(s); mem.Add(p); return p; }

        void FreeAll() { foreach (IntPtr p in mem) Marshal.FreeHGlobal(p); mem.Clear(); }

        static void Check(uint r, string what) { if (r != 0) throw new Exception(what + " failed: 0x" + r.ToString("x8")); }

        public void Dispose()
        {
            if (engine != IntPtr.Zero) { FwpmEngineClose0(engine); engine = IntPtr.Zero; }
            FreeAll();
        }
    }
}
