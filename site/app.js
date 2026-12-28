(() => {
  "use strict";

  const header = document.getElementById("site-header");
  const toggle = document.querySelector(".nav-toggle");
  const nav = document.getElementById("primary-nav");

  // Тень/фон шапки при прокрутке
  if (header) {
    const onScroll = () => header.classList.toggle("scrolled", window.scrollY > 8);
    onScroll();
    window.addEventListener("scroll", onScroll, { passive: true });
  }

  // Мобильное меню
  if (toggle && nav) {
    const setNav = (open) => {
      toggle.setAttribute("aria-expanded", String(open));
      toggle.setAttribute("aria-label", open ? "Закрыть меню" : "Открыть меню");
      nav.classList.toggle("nav-open", open);
    };

    toggle.addEventListener("click", () => {
      setNav(toggle.getAttribute("aria-expanded") !== "true");
    });

    nav.addEventListener("click", (event) => {
      if (event.target.closest("a")) setNav(false);
    });

    document.addEventListener("keydown", (event) => {
      if (event.key === "Escape" && toggle.getAttribute("aria-expanded") === "true") {
        setNav(false);
        toggle.focus();
      }
    });

    document.addEventListener("click", (event) => {
      if (toggle.getAttribute("aria-expanded") !== "true") return;
      if (nav.contains(event.target) || toggle.contains(event.target)) return;
      setNav(false);
    });

    window.addEventListener("resize", () => {
      if (window.innerWidth > 900) setNav(false);
    });
  }

  // Появление блоков при прокрутке
  const reveals = Array.from(document.querySelectorAll(".reveal"));
  if (reveals.length) {
    const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    if ("IntersectionObserver" in window && !reduceMotion) {
      const io = new IntersectionObserver(
        (entries) => {
          entries.forEach((entry) => {
            if (entry.isIntersecting) {
              entry.target.classList.add("in");
              io.unobserve(entry.target);
            }
          });
        },
        { rootMargin: "0px 0px -8% 0px", threshold: 0.08 }
      );
      reveals.forEach((el) => io.observe(el));
    } else {
      reveals.forEach((el) => el.classList.add("in"));
    }
  }

  // Копирование MD5
  const copyBtn = document.querySelector("[data-copy]");
  if (copyBtn) {
    let copyTimer;
    copyBtn.addEventListener("click", async () => {
      const text = copyBtn.getAttribute("data-copy") || "";
      let ok = false;
      try {
        if (navigator.clipboard && window.isSecureContext) {
          await navigator.clipboard.writeText(text);
          ok = true;
        }
      } catch (error) {
        ok = false;
      }
      if (!ok) {
        const area = document.createElement("textarea");
        area.value = text;
        area.setAttribute("readonly", "");
        area.style.position = "fixed";
        area.style.opacity = "0";
        document.body.appendChild(area);
        area.select();
        try {
          ok = document.execCommand("copy");
        } catch (error) {
          ok = false;
        }
        area.remove();
      }
      if (!ok) return;

      copyBtn.classList.add("copied");
      copyBtn.setAttribute("aria-label", "MD5 скопирован");
      copyBtn.setAttribute("title", "Скопировано");
      window.clearTimeout(copyTimer);
      copyTimer = window.setTimeout(() => {
        copyBtn.classList.remove("copied");
        copyBtn.setAttribute("aria-label", "Скопировать MD5");
        copyBtn.setAttribute("title", "Скопировать MD5");
      }, 1600);
    });
  }

  // Лайтбокс для скриншотов
  const lightbox = document.getElementById("lightbox");
  const lbImg = document.getElementById("lb-img");
  const lbCaption = document.getElementById("lb-caption");
  const shots = Array.from(document.querySelectorAll("[data-shot]"));

  if (lightbox && lbImg && lbCaption && shots.length && typeof lightbox.showModal === "function") {
    let current = 0;

    const render = (index) => {
      current = (index + shots.length) % shots.length;
      const btn = shots[current];
      lbImg.src = btn.dataset.shot || "";
      const inner = btn.querySelector("img");
      lbImg.alt = inner ? inner.alt : "";
      lbCaption.textContent = btn.dataset.caption || "";
    };

    shots.forEach((btn, index) => {
      btn.addEventListener("click", () => {
        render(index);
        lightbox.showModal();
      });
    });

    const closeBtn = document.getElementById("lb-close");
    const prevBtn = document.getElementById("lb-prev");
    const nextBtn = document.getElementById("lb-next");

    if (closeBtn) closeBtn.addEventListener("click", () => lightbox.close());
    if (prevBtn) prevBtn.addEventListener("click", () => render(current - 1));
    if (nextBtn) nextBtn.addEventListener("click", () => render(current + 1));

    lightbox.addEventListener("click", (event) => {
      if (event.target === lightbox) lightbox.close();
    });

    lightbox.addEventListener("keydown", (event) => {
      if (event.key === "ArrowLeft") render(current - 1);
      if (event.key === "ArrowRight") render(current + 1);
    });

    lightbox.addEventListener("close", () => {
      lbImg.removeAttribute("src");
      lbImg.alt = "";
    });
  }
})();
