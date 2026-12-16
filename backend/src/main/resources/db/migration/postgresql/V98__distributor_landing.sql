-- Phase 9: a distributor lands on My Network & Income (a login opens on its lowest-numbered menu entry).
-- Only the Distributor role holds distributor.view, so no other login's landing page or menu order changes.
UPDATE acl_menu_items SET sort_order = 1 WHERE menu_key = 'distributor_home';
