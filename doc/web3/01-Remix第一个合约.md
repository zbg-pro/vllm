# 手把手实战：在 Remix 写、编译、部署第一个合约

> 零环境配置，全程在浏览器完成。学完你将拥有一个部署在以太坊测试网上的智能合约。
> 预计耗时：1-2 小时。

---

## 你将做什么

我们要写一个 `SimpleStorage` 合约：它能**存储一个数字**，**读取这个数字**，并且只有**合约主人**能修改它。

虽然简单，但它涵盖了智能合约开发的**完整闭环**：
```
写代码 → 编译 → 部署 → 调用（读+写）→ 部署到测试网 → 区块浏览器查看
```

跑通这一遍，你就理解了整个 Web3 开发的核心流程。

---

## 准备工作

### 1. 装 MetaMask 浏览器钱包
- 访问 https://metamask.io ，安装 Chrome/Edge/Firefox 插件
- 创建钱包，**把 12 个助记词抄下来，离线保存，绝不截图、绝不联网存储、绝不告诉任何人**
- 助记词 = 你的全部资产控制权，丢了谁也救不了

### 2. 切换到 Sepolia 测试网
- 打开 MetaMask → 点击顶部网络选择器 → Add Network → Add a network manually
- 填写：
  - 网络名称：`Sepolia`
  - RPC URL：`https://sepolia.drpc.org`（或 `https://ethereum-sepolia-rpc.publicnode.com`）
  - Chain ID：`11155111`
  - 货币符号：`ETH`
  - 区块浏览器：`https://sepolia.etherscan.io`

### 3. 领取测试币（假币，无价值）
- 访问 https://sepolia-faucet.pk910.de/ （免登录，"挖矿"几秒领一点）
- 或 https://sepoliafaucet.com/ （需 Alchemy 账号）
- 把你的地址粘进去，领取 0.05-0.5 ETH 测试币即可

> 测试币完全免费。**任何要你花真钱领测试币的都是骗子。**

---

## 第 1 步：打开 Remix

访问 👉 **https://remix.ethereum.org**

界面从左到右分为几个区域：
```
┌──────────┬────────────────────┬──────────────────┐
│ 文件浏览器│   代码编辑器        │   部署/编译面板   │
│ (图标栏)  │   (写 Solidity)    │   (下方图标)      │
└──────────┴────────────────────┴──────────────────┘
```

左侧竖排图标栏（最重要）：
- 📁 文件浏览器
- 🔨 编译器（Solidity Compiler）
- 🚀 部署与交易（Deploy & Run Transactions）
- 🔍 插件市场（可装更多功能）

---

## 第 2 步：创建合约文件

1. 在左侧文件浏览器，进入 `contracts` 文件夹
2. 点击顶部的 **新建文件** 按钮（📄 图标）
3. 命名为 `SimpleStorage.sol`

> Solidity 文件都以 `.sol` 结尾。

---

## 第 3 步：写合约代码

把下面的代码完整粘贴进 `SimpleStorage.sol`：

```solidity
// SPDX-License-Identifier: MIT
pragma solidity ^0.8.0;

// 一个简单的存储合约：存一个数字，只有主人能改
contract SimpleStorage {
    // 状态变量：链上永久存储
    uint256 private storedNumber;
    address public owner;

    // 事件：写入日志，前端可监听
    event NumberChanged(address indexed setter, uint256 oldValue, uint256 newValue);

    // 构造函数：部署时执行一次，记录部署者为合约主人
    constructor() {
        owner = msg.sender;
        storedNumber = 0;
    }

    // 修饰器：只有主人才能调用的函数会加上它
    modifier onlyOwner() {
        require(msg.sender == owner, "Not the owner");
        _;
    }

    // 写函数：设置数字（会消耗 Gas，因为改了链上状态）
    function setNumber(uint256 _newNumber) public onlyOwner {
        uint256 oldValue = storedNumber;
        storedNumber = _newNumber;
        emit NumberChanged(msg.sender, oldValue, _newNumber);
    }

    // 读函数：读取数字（view = 只读，不消耗 Gas）
    function getNumber() public view returns (uint256) {
        return storedNumber;
    }
}
```

### 代码逐段解读

| 部分 | 作用 |
|------|------|
| `// SPDX-License-Identifier: MIT` | 声明开源许可证（MIT = 自由使用） |
| `pragma solidity ^0.8.0` | 指定编译器版本（0.8.x，自带溢出检查） |
| `contract SimpleStorage { ... }` | 合约主体，类似 class |
| `uint256 private storedNumber` | 链上状态变量，存数字 |
| `address public owner` | 合约主人地址，public 自动生成 getter |
| `event NumberChanged(...)` | 事件，改值时触发，便于前端监听 |
| `constructor()` | 部署时执行，把部署者设为 owner |
| `modifier onlyOwner` | 权限控制：非主人调用会 revert |
| `msg.sender` | 谁在调用合约（内置全局变量） |
| `require(cond, "msg")` | 条件不满足则回滚交易并报错 |
| `view` | 只读不写，不花 Gas |
| `emit` | 触发事件 |

---

## 第 4 步：编译合约

1. 点击左侧 🔨 图标（Solidity Compiler）
2. 编译器版本选 **0.8.0** 或更高（与 `pragma` 匹配）
3. 点 **Compile SimpleStorage.sol**

成功后：
- 按钮变绿，显示编译成功
- 编译产出两部分（点 "Compilation Details" 可看）：
  - **bytecode**：部署到链上的字节码
  - **ABI**：合约接口描述（前端靠它调用合约）

> 💡 勾选 "Auto compile" 可在保存时自动编译。

---

## 第 5 步：部署到 Remix 虚拟机（免费秒部署）

先用 Remix 内置的虚拟机跑通，**不花一分钱、不等确认**。

1. 点击左侧 🚀 图标（Deploy & Run Transactions）
2. 顶部 **Environment** 下拉选 **Remix VM (Cancun)** 或 **Remix VM (Shanghai)**
   - 这是浏览器里的模拟区块链，每个交易秒出块
3. **Contract** 下拉确认是 `SimpleStorage`
4. 点 **Deploy**（橙色按钮）

部署成功后：
- 下方 **Deployed Contracts** 出现你的合约
- 点开它，能看到几个可点按钮：`owner`、`setNumber`、`getNumber`

---

## 第 6 步：调用合约（先读后写）

展开部署好的合约，你会看到这些按钮：

### 读操作（蓝色按钮，不花 Gas）
- 点 **owner** → 显示当前主人地址（就是你部署时用的虚拟地址）
- 点 **getNumber** → 显示 `0`（初始值）

### 写操作（橙色按钮，会花 Gas）
- 在 **setNumber** 旁的输入框填一个数字，例如 `42`
- 点 **setNumber** → 弹出交易确认 → 确认
- 交易成功后，再点 **getNumber** → 现在显示 `42` ✅

### 测试权限控制
Remix VM 里你可以换一个虚拟地址：
1. 在部署面板的 **Account** 下拉切换到另一个地址
2. 再点 **setNumber** → 会**失败**，报错 `Not the owner`
3. 切回原地址（主人）→ 又能正常修改 ✅

---

## 第 7 步：部署到 Sepolia 测试网（真实上链体验）

现在换真测试网，体验真实的交易确认和区块浏览器。

1. 部署面板 **Environment** 改选 **Injected Provider - MetaMask**
   - 会弹出 MetaMask，确认连接 Remix
   - 确认 MetaMask 当前在 **Sepolia 网络**
2. **Contract** 确认是 `SimpleStorage`，点 **Deploy**
3. MetaMask 弹窗 → 查看交易详情 → 点 **确认**
4. 等待几秒~几十秒，下方出现合约地址 ✅

> 现在你的合约已经真实部署在以太坊 Sepolia 测试网上了！

---

## 第 8 步：在区块浏览器查看

1. 复制部署成功后的合约地址
2. 打开 👉 https://sepolia.etherscan.io
3. 把地址粘进搜索框，回车
4. 你能看到：
   - 合约创建交易
   - 每次 `setNumber` 调用的交易记录
   - 触发的 `NumberChanged` 事件（Logs 标签页）

> 这就是"链上公开透明"的含义——所有操作任何人都能查到。

---

## 第 9 步（进阶）：在 Etherscan 上验证合约源码

验证后，任何人都能在 Etherscan 直接看到源码并交互（"Read Contract" / "Write Contract"）。

1. 在 Etherscan 的合约页面点 **Contract** → **Verify and Publish**
2. 填写：
   - 编译器类型：`Solidity (Single part)`
   - 版本：`v0.8.0`（与你编译时一致）
   - 许可证：`MIT`
3. 粘贴你的 `SimpleStorage.sol` 全部源码
4. 提交验证

成功后合约地址旁会出现绿色 ✅，并多出 **Read Contract** / **Write Contract** 两个标签页，可以直接在网页上调用合约。

---

## 常见问题排查

| 问题 | 解决 |
|------|------|
| 编译报错 `pragma` 版本不匹配 | 编译器版本下拉里选与 `pragma` 一致的 |
| 部署时 MetaMask 报余额不足 | 去 Sepolia 水龙头领测试币 |
| 部署后 `setNumber` 失败 `Not the owner` | 当前 MetaMask 账户不是部署者，切回部署时的账户 |
| 交易一直 pending | 测试网拥堵，稍等或提高一点 Gas 费 |
| MetaMask 连不上 Sepolia | 检查 RPC URL 是否填对，参考准备工作第 2 步 |

---

## 你已经掌握的能力

完成本教程后，你已经：
- ✅ 理解了 Solidity 合约的基本结构
- ✅ 跑通了"写→编译→部署→调用"的完整开发闭环
- ✅ 在真实测试网部署并验证了合约
- ✅ 用区块浏览器查看了链上记录

## 下一步挑战（自己动手）

1. **TodoList 合约**：用 `struct` + 动态数组，实现添加/完成/删除待办事项
2. **简易代币**：用 `mapping(address => uint256)` 记录余额，实现转账函数
3. **学习 Solidity 语法**：去 https://cryptozombies.io 闯关，或看 https://solidity-by-example.org
4. **搭本地环境**：进入学习计划的阶段四，用 Hardhat 管理工程

> 继续学习路线见 👉 [00-Web3学习计划.md](./00-Web3学习计划.md)
