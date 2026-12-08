const signIn = document.querySelector("#sign-in");
const dashboard = document.querySelector("#dashboard");
const settings = document.querySelector("#settings");
const deviceDialog = document.querySelector("#device-dialog");
const createInvite = document.querySelector("#create-invite");
const loginForm = document.querySelector("#login-form");
const loginButton = document.querySelector("#login-button");
const loginError = document.querySelector("#login-error");
const dashboardFeedback = document.querySelector("#dashboard-feedback");
const deviceSections = document.querySelector("#device-sections");
const refreshButton = document.querySelector("#refresh");
const logoutButton = document.querySelector("#logout");
let currentSession = null;
let busy = false;

function element(tag, text, className) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (className) node.className = className;
  return node;
}

function feedback(node, text = "", error = false) {
  node.hidden = !text;
  node.textContent = text;
  node.classList.toggle("error", error);
}

async function request(path, { method = "GET", body } = {}) {
  let response;
  try {
    response = await fetch(path, {
      method,
      headers: body === undefined ? {} : { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
      cache: "no-store",
    });
  } catch {
    throw new Error("앱 서버에 연결할 수 없어요. 네트워크를 확인해 주세요.");
  }
  const result = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(result.message || "요청에 실패했어요. 잠시 뒤 다시 시도해 주세요.");
    error.code = result.code;
    if (error.code === "family") window.location.replace("/");
    throw error;
  }
  return result;
}

function setSession(session) {
  currentSession = session;
  signIn.hidden = Boolean(session);
  dashboard.hidden = !session;
  refreshButton.hidden = !session;
  logoutButton.hidden = !session;
  settings.hidden = !session && createInvite.hidden;
  settings.open = false;
  if (!session) {
    document.querySelector("#lights-list").replaceChildren();
    document.querySelector("#heat-list").replaceChildren();
    document.querySelector("#lights-count").textContent = "";
    document.querySelector("#heat-count").textContent = "";
  }
}

function handleSessionError(error) {
  if (error.code === "session" || error.code === "cloud_auth") {
    if (error.code === "session") setSession(null);
    feedback(currentSession ? dashboardFeedback : loginError, error.message, true);
  } else {
    feedback(dashboardFeedback, error.message, true);
  }
}

function setBusy(value) {
  busy = value;
  deviceSections.setAttribute("aria-busy", String(value));
  refreshButton.disabled = value;
  logoutButton.disabled = value;
  deviceSections.querySelectorAll("button, input").forEach((control) => {
    control.disabled = value;
  });
}

function deviceCard(device) {
  const card = element("article", undefined, "device-card");
  card.dataset.state = String(device.on);
  const info = element("div", undefined, "device-info");
  info.append(element("h3", device.name, "device-name"));
  const status = device.on == null ? "상태 확인 안 됨" : (device.on ? "켜짐" : "꺼짐");
  info.append(element("p", device.on == null ? status : ((device.on ? "● " : "○ ") + status), "device-status"));
  card.append(info);
  if (device.kind === "heat") {
    const current = element("div", undefined, "temperature");
    current.append(element("span", "현재"), element("strong", degrees(device.current)));
    const target = element("button", undefined, "temperature temperature-target");
    target.type = "button";
    target.dataset.control = "temperature";
    target.setAttribute("aria-label", `${device.name} 희망 온도 ${degrees(device.target)}, 조절`);
    target.append(element("span", "희망"), element("strong", degrees(device.target)));
    target.addEventListener("click", () => openDeviceDialog(device, card, "temperature"));
    card.append(current, target);
  }
  const power = element("button", device.on == null ? "?" : undefined, "device-power");
  power.type = "button";
  power.dataset.control = "power";
  if (device.on != null) {
    const icon = element("span", undefined, "power-icon");
    icon.setAttribute("aria-hidden", "true");
    power.append(icon);
  }
  power.setAttribute("aria-label", `${device.name} ${status}, ${device.on == null ? "전원 선택" : device.on ? "끄기" : "켜기"}`);
  power.addEventListener("click", () => device.on == null
    ? openDeviceDialog(device, card, "power") : sendControl(device, card, "power", !device.on));
  card.append(power);
  return card;
}

function degrees(value) {
  return value == null ? "—" : `${value}°`;
}

function openDeviceDialog(device, card, action) {
  const panel = deviceDialog.querySelector("#device-dialog-content");
  panel.replaceChildren();
  deviceDialog.querySelector("h2").textContent = `${device.name} ${action === "power" ? "전원" : "희망 온도"}`;
  if (action === "power") {
    const controls = element("div", undefined, "device-temp");
    for (const on of [true, false]) {
      const button = element("button", on ? "켜기" : "끄기", "secondary");
      button.type = "button";
      button.addEventListener("click", () => {
        deviceDialog.close();
        sendControl(device, card, "power", on);
      });
      controls.append(button);
    }
    panel.append(controls);
  } else {
    const form = element("form", undefined, "device-temp");
    const input = element("input");
    input.type = "number";
    input.inputMode = "numeric";
    input.required = true;
    input.min = device.minimum;
    input.max = device.maximum;
    input.step = 1;
    input.value = device.target ?? "";
    input.setAttribute("aria-label", `${device.name} 희망 온도(섭씨)`);
    const apply = element("button", "적용", "primary");
    apply.type = "submit";
    form.addEventListener("submit", event => {
      event.preventDefault();
      deviceDialog.close();
      sendControl(device, card, "temperature", input.valueAsNumber);
    });
    form.append(input, apply);
    panel.append(form);
  }
  deviceDialog.showModal();
}

function updateSectionSummary(section) {
  const cards = [...document.querySelectorAll(`#${section}-list .device-card`)];
  const count = cards.filter(card => card.dataset.state === "true").length;
  const summary = document.querySelector(`#${section}-count`);
  summary.dataset.active = String(count > 0);
  summary.textContent = count ? `${count}개 켜짐` : cards.some(card => card.dataset.state === "null")
    ? "상태 확인 필요" : cards.length ? "모두 꺼짐" : "";
}

function renderDevices(devices) {
  for (const [kind, section] of [["light", "lights"], ["heat", "heat"]]) {
    const title = kind === "light" ? "조명" : "난방";
    const list = document.querySelector(`#${section}-list`);
    const entries = devices.filter(device => device.kind === kind);
    list.replaceChildren(...entries.map(deviceCard));
    if (!entries.length) list.append(element("p", `${title} 기기가 없어요.`, "empty"));
    updateSectionSummary(section);
  }
}

async function discover() {
  if (busy) return;
  setBusy(true);
  feedback(dashboardFeedback, "sHome에서 조명과 난방 상태를 읽고 있어요.");
  try {
    const result = await request("/api/devices");
    renderDevices(result.devices);
    if (result.partial) {
      feedback(dashboardFeedback, "일부 기기의 상태를 읽지 못했어요. 다시 조회하거나 직방 앱에서 상태를 확인해 주세요.", true);
    } else {
      feedback(dashboardFeedback);
    }
  } catch (error) {
    handleSessionError(error);
  } finally {
    setBusy(false);
  }
}

async function sendControl(device, card, action, value) {
  if (busy) return;
  let focusTarget = null;
  setBusy(true);
  feedback(dashboardFeedback, `${device.name}의 명령을 보내고 상태를 확인하고 있어요.`);
  try {
    const result = await request("/api/device", { method: "PUT", body: { id: device.id, action, value } });
    if (result.device) {
      const updated = deviceCard(result.device);
      card.replaceWith(updated);
      updateSectionSummary(device.kind === "light" ? "lights" : "heat");
      focusTarget = updated.querySelector(`[data-control="${action}"]`);
    } else {
      focusTarget = card.querySelector(`[data-control="${action}"]`);
    }
    if (result.confirmed) {
      const change = action === "temperature" ? `희망 온도를 ${value}°C로 설정했어요.` : value ? "켜졌어요." : "꺼졌어요.";
      feedback(dashboardFeedback, `${device.name} ${change}`);
    } else {
      feedback(dashboardFeedback, `${device.name} · 명령을 보냈지만 반영이 확인되지 않았어요. 실제 기기를 보거나 새로고침해 주세요.`, true);
    }
  } catch (error) {
    handleSessionError(error);
    focusTarget = card.querySelector(`[data-control="${action}"]`);
  } finally {
    setBusy(false);
    focusTarget?.focus({ preventScroll: true });
  }
}

loginForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  if (loginButton.disabled) return;
  const data = new FormData(loginForm);
  const password = document.querySelector("#password");
  loginButton.disabled = true;
  loginButton.textContent = "연결하는 중…";
  feedback(loginError);
  try {
    const session = await request("/api/login", {
      method: "POST",
      body: { username: data.get("username"), password: data.get("password") },
    });
    setSession(session);
    document.querySelector("#dashboard-title").focus();
    await discover();
  } catch (error) {
    feedback(loginError, error.message, true);
  } finally {
    password.value = "";
    loginButton.disabled = false;
    loginButton.textContent = "로그인";
  }
});

refreshButton.addEventListener("click", discover);
logoutButton.addEventListener("click", async () => {
  settings.open = false;
  if (busy) return;
  setBusy(true);
  try {
    await request("/api/logout", { method: "POST", body: {} });
    setSession(null);
    feedback(loginError);
    loginForm.elements.username.focus();
  } catch (error) {
    handleSessionError(error);
  } finally {
    setBusy(false);
  }
});

request("/api/session").then((session) => {
  setSession(session);
  return discover();
}).catch((error) => {
  if (error.code !== "session") feedback(loginError, error.message, true);
});


const inviteDialog = document.querySelector("#invite-dialog");
const inviteMessage = document.querySelector("#invite-message");
const inviteFeedback = document.querySelector("#invite-feedback");
const copyInvite = document.querySelector("#copy-invite");

request("/api/family").then(result => {
  createInvite.hidden = !result.canInvite;
  settings.hidden = !currentSession && !result.canInvite;
}).catch(() => {});

createInvite.addEventListener("click", async () => {
  settings.open = false;
  createInvite.disabled = true;
  inviteMessage.value = "";
  copyInvite.hidden = true;
  inviteFeedback.textContent = "초대 코드를 만들고 있어요.";
  inviteDialog.showModal();
  try {
    const { invite } = await request("/api/family/invites", { method: "POST", body: {} });
    inviteMessage.value = `우리집에 초대합니다. ${window.location.origin}/
초대 코드: ${invite}`;
    copyInvite.hidden = false;
    inviteFeedback.textContent = "";
  } catch (error) {
    inviteFeedback.textContent = error.message;
  } finally {
    createInvite.disabled = false;
  }
});

copyInvite.addEventListener("click", async () => {
  try {
    await navigator.clipboard.writeText(inviteMessage.value);
    inviteFeedback.textContent = "복사했어요. 가족에게 보내세요.";
  } catch {
    inviteMessage.select();
    inviteFeedback.textContent = "선택한 내용을 복사해 주세요.";
  }
});
