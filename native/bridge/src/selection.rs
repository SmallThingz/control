use crate::state::Hub;

#[derive(Default)]
pub struct Selection {
    pairing: Option<String>,
    target: Option<String>,
}

impl Selection {
    pub fn observe(&mut self, hub: &Hub) {
        let Some(current) = hub.pairing() else {
            self.target = None;
            return;
        };
        if self.pairing.as_deref() == Some(current) {
            return;
        }
        // Only a fresh MCP client gets a default. A replacement phone pairing
        // must never change the destination of an existing client's commands.
        self.target = if self.pairing.is_none() {
            ["termux", "android", "shizuku", "root"]
                .into_iter()
                .find(|pc| hub.permits(pc))
                .map(str::to_owned)
        } else {
            None
        };
        self.pairing = Some(current.to_owned());
    }

    pub fn choose(&mut self, target: &str) {
        self.target = Some(target.to_owned());
    }
    pub fn current(&self) -> Option<&str> {
        self.target.as_deref()
    }
    pub fn display(&self) -> Option<&str> {
        // Preserve the historical offline preference before the first pairing.
        if self.pairing.is_none() {
            Some("termux")
        } else {
            self.current()
        }
    }
}
