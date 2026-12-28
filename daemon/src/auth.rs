//! Decides who may talk to the localhost API.
//!
//! Every app on the phone can reach 127.0.0.1, so the daemon asks the kernel which UID owns the
//! client socket and serves only root and the Altin app. No shared secret has to leave root.

use std::fs;
use std::net::SocketAddr;

const APP_PACKAGE: &str = "dev.local.altinvpn";
/// 127.0.0.1 as printed by /proc/net/tcp; in tcp6 it is the tail of the IPv4-mapped address.
const LOOPBACK_HEX: &str = "0100007F";

pub fn is_trusted_client(peer: SocketAddr, server_port: u16) -> bool {
    let uid = ["/proc/net/tcp", "/proc/net/tcp6"]
        .iter()
        .filter_map(|path| fs::read_to_string(path).ok())
        .find_map(|table| find_client_uid(&table, peer.port(), server_port));
    match uid {
        Some(0) => true,
        Some(uid) => fs::read_to_string("/data/system/packages.list")
            .ok()
            .and_then(|list| find_package_uid(&list, APP_PACKAGE))
            == Some(uid),
        None => false,
    }
}

/// Finds the owner of the client end of a loopback connection.
///
/// Closed sockets stay listed with uid 0 and inode 0, so a zero inode must never count as root:
/// otherwise any app could send a request, close the socket and be taken for uid 0.
fn find_client_uid(table: &str, client_port: u16, server_port: u16) -> Option<u32> {
    let local = format!("{}:{:04X}", LOOPBACK_HEX, client_port);
    let remote = format!("{}:{:04X}", LOOPBACK_HEX, server_port);
    table.lines().skip(1).find_map(|line| {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() < 10 || !cols[1].ends_with(&local) || !cols[2].ends_with(&remote) {
            return None;
        }
        if cols[9] == "0" {
            return None;
        }
        cols[7].parse().ok()
    })
}

fn find_package_uid(list: &str, package: &str) -> Option<u32> {
    list.lines().find_map(|line| {
        let mut cols = line.split_whitespace();
        (cols.next() == Some(package)).then(|| cols.next()?.parse().ok())?
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const HEADER: &str = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n";

    fn row(local: &str, remote: &str, state: &str, uid: u32, inode: u32) -> String {
        format!("   0: {local} {remote} {state} 00000000:00000000 00:00000000 00000000 {uid:5}        0 {inode} 1 0\n")
    }

    #[test]
    fn finds_client_and_not_the_server_end() {
        let table = HEADER.to_string()
            + &row("0100007F:238B", "0100007F:9C40", "01", 0, 11)
            + &row("0100007F:9C40", "0100007F:238B", "01", 10234, 12);
        assert_eq!(find_client_uid(&table, 40000, 9099), Some(10234));
    }

    #[test]
    fn finds_ipv4_mapped_client() {
        let prefix = "0000000000000000FFFF0000";
        let table = HEADER.to_string()
            + &row(&format!("{prefix}0100007F:9C40"), &format!("{prefix}0100007F:238B"), "01", 10234, 12);
        assert_eq!(find_client_uid(&table, 40000, 9099), Some(10234));
    }

    #[test]
    fn closed_socket_is_not_root() {
        for state in ["05", "06"] {
            let table = HEADER.to_string() + &row("0100007F:9C40", "0100007F:238B", state, 0, 0);
            assert_eq!(find_client_uid(&table, 40000, 9099), None);
        }
    }

    #[test]
    fn half_closed_root_client_is_still_root() {
        // action.sh: `nc` shuts down its write side but keeps the socket open for the reply.
        let table = HEADER.to_string() + &row("0100007F:9C40", "0100007F:238B", "05", 0, 77);
        assert_eq!(find_client_uid(&table, 40000, 9099), Some(0));
    }

    #[test]
    fn same_port_to_another_server_is_ignored() {
        let table = HEADER.to_string() + &row("0100007F:9C40", "0100007F:1F90", "01", 0, 5);
        assert_eq!(find_client_uid(&table, 40000, 9099), None);
    }

    #[test]
    fn package_name_must_match_exactly() {
        let list = "dev.local.altinvpn.fake 10999 0 /x\ndev.local.altinvpn 10234 0 /y\n";
        assert_eq!(find_package_uid(list, APP_PACKAGE), Some(10234));
        assert_eq!(find_package_uid("other 1 0 /x\n", APP_PACKAGE), None);
    }
}
