// Run from the repository root: node --test Tests/website/mobile-navigation.test.cjs
const { test } = require("node:test");
const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const html = readFileSync(path.join(__dirname, "../../website/index.html"), "utf8");

function setup({ innerHeight = 800, navBottom = 144, visualViewport } = {}) {
  let open = false;
  let bodyLocked = false;
  let focus;
  let expanded = "false";

  function eventTarget() {
    const listeners = new Map();
    return {
      addEventListener(name, handler) {
        if (!listeners.has(name)) listeners.set(name, []);
        listeners.get(name).push(handler);
      },
      emit(name, event = {}) {
        (listeners.get(name) || []).forEach((handler) => handler(event));
      }
    };
  }

  function makeClassList(onChange) {
    const set = new Set();
    return {
      contains: (cls) => set.has(cls),
      remove: (cls) => {
        set.delete(cls);
        onChange?.(cls, false);
      },
      toggle(cls, next = !set.has(cls)) {
        if (next) set.add(cls);
        else set.delete(cls);
        onChange?.(cls, next);
        return next;
      }
    };
  }

  function makeDropdown(name) {
    let itemExpanded = "false";
    const item = { classList: makeClassList() };
    const button = {
      ...eventTarget(),
      setAttribute(attr, value) {
        assert.equal(attr, "aria-expanded");
        itemExpanded = value;
      },
      closest(selector) {
        assert.equal(selector, "li");
        return item;
      },
      focus() { focus = name; }
    };
    return {
      button,
      item,
      state: () => ({ open: item.classList.contains("open"), expanded: itemExpanded })
    };
  }

  const product = makeDropdown("product");
  const useCases = makeDropdown("use-cases");
  const faqLink = eventTarget();
  const githubLink = eventTarget();

  const nav = {
    ...eventTarget(),
    contains: (target) => Boolean(target?.insideNav),
    classList: makeClassList((cls, next) => { if (cls === "open") open = next; }),
    getBoundingClientRect: () => ({ bottom: navBottom })
  };
  const burger = {
    ...eventTarget(),
    setAttribute(name, value) {
      assert.equal(name, "aria-expanded");
      expanded = value;
    },
    focus() { focus = "burger"; }
  };
  const menu = {
    scrollTop: 42,
    style: { maxHeight: "" },
    querySelector(selector) {
      assert.equal(selector, "button, a");
      return product.button;
    },
    querySelectorAll(selector) {
      if (selector === "button[aria-controls]") return [product.button, useCases.button];
      if (selector === "a") return [faqLink, githubLink];
      assert.fail(`Unexpected selector: ${selector}`);
    }
  };
  const mobile = { ...eventTarget(), matches: true };
  const win = { ...eventTarget(), innerHeight, visualViewport };
  const doc = {
    ...eventTarget(),
    body: {
      classList: makeClassList((cls, next) => { if (cls === "nav-open") bodyLocked = next; })
    },
    querySelectorAll: () => []
  };
  const elements = { "#nav": nav, "#burger": burger, "#primary-menu": menu };
  const script = html.split("// Mobile nav + footer accordion")[1].split("// Scroll reveal")[0];
  vm.runInNewContext(script, {
    $: selector => elements[selector],
    matchMedia: query => {
      assert.equal(query, "(max-width: 960px)");
      return mobile;
    },
    window: win,
    document: doc
  });

  return {
    nav,
    burger,
    mobile,
    win,
    doc,
    product,
    useCases,
    faqLink,
    state: () => ({
      open,
      expanded,
      bodyLocked,
      focus,
      maxHeight: menu.style.maxHeight,
      scrollTop: menu.scrollTop,
      product: product.state(),
      useCases: useCases.state()
    })
  };
}

test("menu button declares the controlled element and initial collapsed state", () => {
  assert.match(html, /<ul class="menu" id="primary-menu">/);
  const button = html.match(/<button[^>]*id="burger"[^>]*>/)[0];
  assert.match(button, /aria-controls="primary-menu"/);
  assert.match(button, /aria-expanded="false"/);
});

test("mobile dropdown buttons declare controlled panels and start collapsed", () => {
  assert.match(html, /<button[^>]*type="button"[^>]*aria-haspopup="true"[^>]*aria-expanded="false"[^>]*aria-controls="mega-product"[^>]*>Product /);
  assert.match(html, /<div class="mega" id="mega-product">/);
  assert.match(html, /<button[^>]*type="button"[^>]*aria-haspopup="true"[^>]*aria-expanded="false"[^>]*aria-controls="mega-use-cases"[^>]*>Use cases /);
  assert.match(html, /<div class="mega" id="mega-use-cases">/);
});

test("mobile CSS keeps dropdowns collapsed, unshifted on hover/focus-within, and scrollable", () => {
  const mobileCss = html.split("@media (max-width: 960px) {")[1].split("@media (max-width: 520px)")[0];
  assert.match(mobileCss, /\.nav\.open \.menu \{[^}]*top:\s*100%/);
  assert.match(mobileCss, /\.nav\.open \.menu \{[^}]*overflow-y:\s*auto/);
  assert.match(mobileCss, /\.nav\.open \.menu \{[^}]*overscroll-behavior:\s*contain/);
  assert.match(mobileCss, /\.nav\.open \.menu > li:hover > \.mega,\s*\.nav\.open \.menu > li:focus-within > \.mega \{[^}]*display:\s*none[^}]*position:\s*static[^}]*transform:\s*none/);
  assert.match(mobileCss, /\.nav\.open \.menu > li\.open:hover > \.mega,\s*\.nav\.open \.menu > li\.open:focus-within > \.mega \{ display: grid; \}/);
  assert.match(mobileCss, /\.nav\.open \.menu > li:hover svg\.chev,\s*\.nav\.open \.menu > li:focus-within svg\.chev \{ transform: none; \}/);
  assert.match(mobileCss, /body\.nav-open \{ overflow: hidden; \}/);
});

test("opening moves focus to the first visible control and synchronizes aria-expanded and scroll lock", () => {
  const { burger, state } = setup({ innerHeight: 700, navBottom: 150 });
  burger.emit("click");
  assert.deepEqual(state(), {
    open: true,
    expanded: "true",
    bodyLocked: true,
    focus: "product",
    maxHeight: "550px",
    scrollTop: 0,
    product: { open: false, expanded: "false" },
    useCases: { open: false, expanded: "false" }
  });
  burger.emit("click");
  assert.deepEqual(state(), {
    open: false,
    expanded: "false",
    bodyLocked: false,
    focus: "burger",
    maxHeight: "",
    scrollTop: 0,
    product: { open: false, expanded: "false" },
    useCases: { open: false, expanded: "false" }
  });
});

test("dropdowns toggle independently on mobile and reset when the menu closes", () => {
  const { burger, product, useCases, state } = setup();
  burger.emit("click");
  product.button.emit("click");
  assert.deepEqual(state().product, { open: true, expanded: "true" });
  assert.deepEqual(state().useCases, { open: false, expanded: "false" });
  useCases.button.emit("click");
  assert.deepEqual(state().product, { open: true, expanded: "true" });
  assert.deepEqual(state().useCases, { open: true, expanded: "true" });
  product.button.emit("click");
  assert.deepEqual(state().product, { open: false, expanded: "false" });
  assert.deepEqual(state().useCases, { open: true, expanded: "true" });
  burger.emit("click");
  assert.deepEqual(state().product, { open: false, expanded: "false" });
  assert.deepEqual(state().useCases, { open: false, expanded: "false" });
});

test("dropdown clicks on desktop do not toggle mobile accordion state", () => {
  const { mobile, product, state } = setup();
  mobile.matches = false;
  product.button.emit("click");
  assert.deepEqual(state().product, { open: false, expanded: "false" });
});

test("clicking a navigation link on mobile closes the menu and collapses dropdowns", () => {
  const { burger, product, faqLink, state } = setup();
  burger.emit("click");
  product.button.emit("click");
  faqLink.emit("click");
  assert.equal(state().open, false);
  assert.equal(state().expanded, "false");
  assert.equal(state().bodyLocked, false);
  assert.equal(state().maxHeight, "");
  assert.deepEqual(state().product, { open: false, expanded: "false" });
});

test("viewport resize updates open menu maxHeight using visualViewport when available", () => {
  const vvListeners = new Map();
  const visualViewport = {
    offsetTop: 10,
    height: 600,
    addEventListener(name, handler) {
      if (!vvListeners.has(name)) vvListeners.set(name, []);
      vvListeners.get(name).push(handler);
    }
  };
  const { burger, win, state } = setup({ innerHeight: 800, navBottom: 140, visualViewport });
  burger.emit("click");
  assert.equal(state().maxHeight, "470px");
  visualViewport.height = 500;
  vvListeners.get("resize").forEach((handler) => handler());
  assert.equal(state().maxHeight, "370px");
  visualViewport.offsetTop = 0;
  win.emit("resize");
  assert.equal(state().maxHeight, "360px");
});

test("Escape closes an open mobile menu, resets dropdowns, and restores toggle focus", () => {
  const { burger, nav, product, state } = setup();
  burger.emit("click");
  product.button.emit("click");
  let prevented = false;
  nav.emit("keydown", { key: "Escape", preventDefault() { prevented = true; } });
  assert.equal(prevented, true);
  assert.equal(state().open, false);
  assert.equal(state().expanded, "false");
  assert.equal(state().bodyLocked, false);
  assert.equal(state().focus, "burger");
  assert.deepEqual(state().product, { open: false, expanded: "false" });
});

test("clicking or tapping outside the open mobile menu closes it without stealing focus", () => {
  const { burger, doc, product, state } = setup();
  burger.emit("click");
  product.button.emit("click");
  doc.emit("click", { target: { insideNav: true } });
  assert.equal(state().open, true);
  assert.equal(state().bodyLocked, true);
  assert.deepEqual(state().product, { open: true, expanded: "true" });

  doc.emit("click", { target: { insideNav: false } });
  assert.equal(state().open, false);
  assert.equal(state().expanded, "false");
  assert.equal(state().bodyLocked, false);
  assert.equal(state().maxHeight, "");
  assert.equal(state().focus, "product");
  assert.deepEqual(state().product, { open: false, expanded: "false" });

  burger.emit("click");
  product.button.emit("click");
  doc.emit("pointerdown", { target: { insideNav: false } });
  assert.equal(state().open, false);
  assert.equal(state().bodyLocked, false);
  assert.deepEqual(state().product, { open: false, expanded: "false" });

  burger.emit("click");
  product.button.emit("click");
  doc.emit("focusin", { target: { insideNav: true } });
  assert.equal(state().open, true);
  doc.emit("focusin", { target: { insideNav: false } });
  assert.equal(state().open, false);
  assert.equal(state().expanded, "false");
  assert.equal(state().bodyLocked, false);
  assert.equal(state().focus, "product");
  assert.deepEqual(state().product, { open: false, expanded: "false" });
});

test("outside clicks and focus changes on desktop do not interfere with the menu", () => {
  const { burger, doc, mobile, state } = setup();
  burger.emit("click");
  mobile.matches = false;
  doc.emit("pointerdown", { target: { insideNav: false } });
  doc.emit("click", { target: { insideNav: false } });
  doc.emit("focusin", { target: { insideNav: false } });
  assert.equal(state().open, true);
});

test("other keys and Escape on a closed menu are left alone", () => {
  const { burger, nav, state } = setup();
  const preventDefault = () => assert.fail("Unexpected preventDefault");
  nav.emit("keydown", { key: "Escape", preventDefault });
  burger.emit("click");
  nav.emit("keydown", { key: "Tab", preventDefault });
  assert.equal(state().open, true);
});

test("crossing the desktop breakpoint clears mobile state without reopening on return", () => {
  const { burger, mobile, product, state } = setup();
  burger.emit("click");
  product.button.emit("click");
  mobile.matches = false;
  mobile.emit("change");
  assert.equal(state().open, false);
  assert.equal(state().expanded, "false");
  assert.equal(state().bodyLocked, false);
  assert.equal(state().maxHeight, "");
  assert.deepEqual(state().product, { open: false, expanded: "false" });
  mobile.matches = true;
  mobile.emit("change");
  assert.equal(state().open, false);
});

test("Escape on desktop is not intercepted", () => {
  const { nav, mobile } = setup();
  mobile.matches = false;
  nav.emit("keydown", { key: "Escape", preventDefault() { assert.fail("Desktop Escape intercepted"); } });
});
