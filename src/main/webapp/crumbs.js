// Shared breadcrumb renderer.
//
// To add a new page:
//   1. Add a MAP entry: filename -> { label, parent (optional) }.
//   2. In the page, include once in <head>:
//        <script src="crumbs.js" defer></script>
//      and place the target element where the trail should appear:
//        <nav id="crumbs"></nav>
//   3. For a dynamic current-page label (e.g. a customer name), call
//        window.crumbs.setCurrent('Orders for Alice');
//      after your data has loaded.
(function () {
    const MAP = {
        'landing.html':         { label: 'My Customers' },
        'maintenance.html':     { label: 'Maintenance',     parent: 'landing.html' },
        'customer-orders.html': { label: 'Orders',          parent: 'landing.html' },
        'new-order.html':       { label: 'New order',       parent: 'landing.html' },
        'add-customer.html':    { label: 'Add customer',    parent: 'landing.html' },
        'password.html':        { label: 'Change password', parent: 'maintenance.html' },
        'customers.html':       { label: 'Customers',       parent: 'maintenance.html' },
        'inventory.html':       { label: 'Inventory',       parent: 'maintenance.html' }
    };

    const STYLE =
        'nav.crumbs { padding: 0.85rem 2rem 0; font-size: 0.9rem; color: #555; }' +
        'nav.crumbs a { color: #2563eb; text-decoration: none; }' +
        'nav.crumbs a:hover { text-decoration: underline; }' +
        'nav.crumbs .sep { color: #9ca3af; margin: 0 0.4rem; }' +
        'nav.crumbs .current { color: #111; font-weight: 500; }';

    const esc = s => String(s)
        .replaceAll('&', '&amp;').replaceAll('<', '&lt;')
        .replaceAll('>', '&gt;').replaceAll('"', '&quot;');

    function currentFile() {
        const p = window.location.pathname;
        const seg = p.substring(p.lastIndexOf('/') + 1);
        return seg || 'landing.html';
    }

    function chainFor(file) {
        const out = [];
        for (let cur = file; cur && MAP[cur]; cur = MAP[cur].parent) out.unshift(cur);
        return out;
    }

    function injectStyle() {
        const s = document.createElement('style');
        s.textContent = STYLE;
        document.head.appendChild(s);
    }

    function render() {
        const target = document.getElementById('crumbs');
        if (!target) return;
        const chain = chainFor(currentFile());
        if (!chain.length) { target.hidden = true; return; }
        target.setAttribute('aria-label', 'Breadcrumb');
        target.className = 'crumbs';
        target.innerHTML = chain.map((f, i) => {
            const label = esc(MAP[f].label);
            if (i === chain.length - 1) {
                return '<span class="current" id="crumb-current">' + label + '</span>';
            }
            return '<a href="' + esc(f) + '">' + label + '</a>'
                 + '<span class="sep">&rsaquo;</span>';
        }).join('');
    }

    window.crumbs = {
        setCurrent(text) {
            const el = document.getElementById('crumb-current');
            if (el) el.textContent = text;
        },
        register(file, entry) { MAP[file] = entry; render(); }
    };

    injectStyle();
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', render);
    } else {
        render();
    }
})();
